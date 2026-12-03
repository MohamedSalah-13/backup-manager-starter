package io.github.mohamedsalah13.backupmanager.core.schedule;

import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * When the scheduler books a job's runs, and when it makes up one that was missed while the
 * application was down (#16). The clock is fixed, so each booking is read back exactly through
 * {@link BackupScheduler#nextRunOf} instead of being waited for.
 */
@Timeout(30)
class BackupSchedulerTest {

    private static final String JOB = "sales-db";
    /** A Tuesday morning; the daily run at 02:30 is six and a half hours past. */
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 3, 10, 9, 0, 0, 0, ZoneOffset.UTC);
    private static final Clock CLOCK = Clock.fixed(NOW.toInstant(), ZoneOffset.UTC);
    private static final Schedule DAILY = Schedule.cron("0 30 2 * * *", ZoneOffset.UTC);

    private BackupScheduler scheduler;

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.close();
        }
    }

    // ---------------------------------------------------------- catching up

    @Test
    void aRunMissedWhileTheApplicationWasClosedIsMadeUpShortlyAfterStart() {
        start(DAILY.catchUpIfMissed(Duration.ofMinutes(5)), lastBackupAt(NOW.minusDays(1).withHour(2).withMinute(30)));

        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusMinutes(5));
    }

    @Test
    void aJobThatNeverBackedUpCountsAsHavingMissedItsRun() {
        start(DAILY.catchUpIfMissed(true), noBackups());

        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plus(Schedule.DEFAULT_CATCH_UP_DELAY));
    }

    @Test
    void aRunThatHappenedKeepsTheNextDueTime() {
        start(DAILY.catchUpIfMissed(true), lastBackupAt(NOW.withHour(2).withMinute(30).withSecond(4)));

        assertThat(scheduler.nextRunOf(JOB)).contains(tomorrowAt0230());
    }

    @Test
    void aManualBackupSinceTheDueTimeAlsoCounts() {
        start(DAILY.catchUpIfMissed(true), lastBackupAt(NOW.withHour(8)));

        assertThat(scheduler.nextRunOf(JOB)).contains(tomorrowAt0230());
    }

    @Test
    void aBackupTakenBeforeTheDueTimeDoesNotCoverIt() {
        // Taken at 01:00, so whatever changed before 02:30 is in no backup.
        start(DAILY.catchUpIfMissed(Duration.ofMinutes(5)), lastBackupAt(NOW.withHour(1)));

        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusMinutes(5));
    }

    @Test
    void withoutCatchUpAMissedRunWaitsForTheNextDueTime() {
        start(DAILY, noBackups());

        assertThat(scheduler.nextRunOf(JOB)).contains(tomorrowAt0230());
    }

    @Test
    void noRunIsAddedWhenTheScheduleFiresBeforeTheCatchUpWould() {
        // Hourly, opened at 09:59:30 with the 09:00 run missed: a catch-up a minute later would
        // land just after the 10:00 run.
        ZonedDateTime now = NOW.withMinute(59).withSecond(30);
        scheduler = new BackupScheduler(job -> { }, Clock.fixed(now.toInstant(), ZoneOffset.UTC),
                lastBackupAt(NOW.minusHours(1)));
        scheduler.schedule(job(Schedule.cron("0 0 * * * *", ZoneOffset.UTC).catchUpIfMissed(true)));
        scheduler.start();

        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusHours(1));
    }

    @Test
    void aFixedIntervalCatchesUpOnceTheIntervalHasPassedSinceTheLastBackup() {
        Schedule everySixHours = Schedule.every(Duration.ofHours(6)).catchUpIfMissed(true);

        start(everySixHours, lastBackupAt(NOW.minusHours(7)));
        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusMinutes(1));
        scheduler.close();

        start(everySixHours, lastBackupAt(NOW.minusHours(5)));
        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusHours(6));
    }

    @Test
    void aJobScheduledWhileTheSchedulerRunsIsCheckedToo() {
        scheduler = new BackupScheduler(job -> { }, CLOCK, noBackups());
        scheduler.start();

        scheduler.schedule(job(DAILY.catchUpIfMissed(true)));

        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusMinutes(1));
    }

    @Test
    void aHistoryThatCannotBeReadLeavesTheScheduleAsItWas() {
        start(DAILY.catchUpIfMissed(true), jobName -> {
            throw new IllegalStateException("the catalog is locked");
        });

        assertThat(scheduler.nextRunOf(JOB)).contains(tomorrowAt0230());
    }

    @Test
    void theCatchUpRunsAndTheScheduleCarriesOnFromThere() throws InterruptedException {
        CountDownLatch fired = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        scheduler = new BackupScheduler(job -> {
            runs.incrementAndGet();
            fired.countDown();
        }, CLOCK, noBackups());
        scheduler.schedule(job(DAILY.catchUpIfMissed(Duration.ZERO)));
        scheduler.start();

        assertThat(fired.await(10, TimeUnit.SECONDS)).as("the catch-up fired").isTrue();
        waitUntil(() -> scheduler.nextRunOf(JOB).filter(tomorrowAt0230()::equals).isPresent());
        assertThat(runs).hasValue(1);
        assertThat(scheduler.lastRunOf(JOB)).contains(NOW);
    }

    // ------------------------------------------------------- first bookings

    @Test
    void theFirstRunOfAFixedIntervalWaitsItsInitialDelay() {
        start(Schedule.every(Duration.ofHours(6), Duration.ofMinutes(10)), noBackups());

        assertThat(scheduler.nextRunOf(JOB)).contains(NOW.plusMinutes(10));
    }

    // ------------------------------------------------- the schedule's setting

    @Test
    void catchingUpIsASettingOfACopy() {
        Schedule catchingUp = DAILY.catchUpIfMissed(Duration.ofMinutes(3));

        assertThat(DAILY.isCatchUpIfMissed()).isFalse();
        assertThat(catchingUp.isCatchUpIfMissed()).isTrue();
        assertThat(catchingUp.getCatchUpDelay()).isEqualTo(Duration.ofMinutes(3));
        assertThat(catchingUp.getCron()).isEqualTo(DAILY.getCron());
        assertThat(catchingUp.getZone()).isEqualTo(DAILY.getZone());
        assertThat(catchingUp.catchUpIfMissed(false).isCatchUpIfMissed()).isFalse();
        assertThat(catchingUp.catchUpIfMissed(false).getCatchUpDelay()).isNull();
    }

    @Test
    void aManualScheduleHasNoRunToCatchUp() {
        assertThatThrownBy(() -> Schedule.manual().catchUpIfMissed(true))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("manual");
        assertThat(Schedule.manual().catchUpIfMissed(false).isCatchUpIfMissed()).isFalse();
    }

    @Test
    void aNegativeCatchUpDelayIsRefused() {
        assertThatThrownBy(() -> DAILY.catchUpIfMissed(Duration.ofSeconds(-1)))
                .isInstanceOf(BackupException.Configuration.class);
    }

    // ----------------------------------------------------------------- helpers

    private void start(Schedule schedule, Function<String, Optional<Instant>> lastBackup) {
        scheduler = new BackupScheduler(job -> { }, CLOCK, lastBackup);
        scheduler.schedule(job(schedule));
        scheduler.start();
    }

    private static BackupJob job(Schedule schedule) {
        return BackupJob.builder(JOB)
                .source(new NoSource())
                .destination(new LocalStorageProvider("unused", Path.of("unused")))
                .schedule(schedule)
                .build();
    }

    private static Function<String, Optional<Instant>> lastBackupAt(ZonedDateTime when) {
        return jobName -> Optional.of(when.toInstant());
    }

    private static Function<String, Optional<Instant>> noBackups() {
        return jobName -> Optional.empty();
    }

    private static ZonedDateTime tomorrowAt0230() {
        return NOW.plusDays(1).withHour(2).withMinute(30);
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("reached within 10 s").isNegative();
            Thread.sleep(20);
        }
    }

    /** The scheduler only hands the job to its runner; nothing here is ever dumped. */
    private static final class NoSource implements BackupSource {

        @Override
        public String type() {
            return "none";
        }

        @Override
        public void dump(BackupContext ctx, OutputStream out) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) {
            throw new UnsupportedOperationException();
        }
    }
}
