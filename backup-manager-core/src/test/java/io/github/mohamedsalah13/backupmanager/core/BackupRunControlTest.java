package io.github.mohamedsalah13.backupmanager.core;

import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.catalog.BackupManifest;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * How a run is retried, kept to one at a time per job, and stopped when it overruns:
 * issues #6, #7 and #8. Also the backup at shutdown, which is bounded the same way, and the
 * catch-up of a missed run, which reads the catalog: #16.
 */
@Timeout(60)
class BackupRunControlTest {

    private static final String JOB = "orders";
    private static final byte[] PAYLOAD = "order 1\norder 2\n".getBytes(StandardCharsets.UTF_8);
    private static final Duration QUICK_RETRY = Duration.ofMillis(20);

    @TempDir
    Path temp;

    private ControlledSource source;
    private BackupManager manager;

    @BeforeEach
    void setUp() {
        source = new ControlledSource();
    }

    @AfterEach
    void tearDown() {
        if (source != null) {
            source.releaseEverything();
        }
        if (manager != null) {
            manager.close();
        }
    }

    // ------------------------------------------------------------- #6 retries

    @Test
    void aDestinationThatRecoversIsRetriedWithoutDumpingAgain() {
        FlakyDestination nas = new FlakyDestination("nas", temp.resolve("nas"), 2);
        start(job().destination(nas).maxRetries(2).retryDelay(QUICK_RETRY));

        BackupRecord record = manager.backupNow(JOB);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(source.dumps).hasValue(1);
        assertThat(nas.artifactStores).hasValue(3);
        assertThat(manager.history(JOB)).hasSize(1);
    }

    @Test
    void aDestinationThatStaysDownLeavesOnePartialRecordFromOneDump() throws IOException {
        FlakyDestination nas = new FlakyDestination("nas", temp.resolve("nas"), Integer.MAX_VALUE);
        start(job()
                .destination(new LocalStorageProvider("disk", temp.resolve("disk")))
                .destination(nas)
                .maxRetries(2)
                .retryDelay(QUICK_RETRY));

        BackupRecord record = manager.backupNow(JOB);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.PARTIAL);
        assertThat(record.getErrorMessage()).contains("nas");
        assertThat(source.dumps).hasValue(1);
        assertThat(nas.artifactStores).hasValue(3);
        assertThat(manager.history(JOB)).hasSize(1);
        assertThat(artifactsIn(temp.resolve("disk"))).hasSize(1);
    }

    @Test
    void aFailedDumpIsRetriedAndTheRunKeepsOneRecord() {
        source.failingDumps = 1;
        start(job().destination(disk()).maxRetries(2).retryDelay(QUICK_RETRY));

        BackupRecord record = manager.backupNow(JOB);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(source.dumps).hasValue(2);
        assertThat(manager.history(JOB)).extracting(BackupRecord::getStatus)
                .containsExactly(BackupStatus.SUCCESS);
    }

    @Test
    void aDumpThatKeepsFailingEndsAsOneFailedRecord() {
        source.failingDumps = Integer.MAX_VALUE;
        start(job().destination(disk()).maxRetries(2).retryDelay(QUICK_RETRY));

        BackupRecord record = manager.backupNow(JOB);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("the database is unreachable");
        assertThat(source.dumps).hasValue(3);
        assertThat(manager.history(JOB)).hasSize(1);
    }

    @Test
    void aConfigurationErrorIsNotRetried() {
        source.invalid = true;
        start(job().destination(disk()).maxRetries(2).retryDelay(QUICK_RETRY));

        BackupRecord record = manager.backupNow(JOB);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(source.validations).hasValue(1);
        assertThat(manager.history(JOB)).hasSize(1);
    }

    // ---------------------------------------------------------- #7 one at a time

    @Test
    void aSecondBackupOfARunningJobIsRefused() throws Exception {
        start(job().destination(disk()));
        source.holdDumps();

        CompletableFuture<BackupRecord> first = manager.backupAsync(JOB);
        source.awaitDump();

        CompletableFuture<BackupRecord> second = manager.backupAsync(JOB);
        assertThat(refusal(second))
                .isInstanceOf(BackupException.Busy.class)
                .hasMessageContaining(JOB)
                .hasMessageContaining("backup");
        assertThatThrownBy(() -> manager.backupNow(JOB))
                .isInstanceOf(BackupException.Busy.class)
                .hasMessageContaining(JOB);
        assertThat(manager.isRunning(JOB)).isTrue();

        source.releaseDumps();

        assertThat(first.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(manager.isRunning(JOB)).isFalse();
        assertThat(source.dumps).hasValue(1);
        assertThat(manager.history(JOB)).hasSize(1);
    }

    @Test
    void aRefusedRunDoesNotWithdrawTheCancelOfTheRunningOne() throws Exception {
        start(job().destination(disk()));
        source.holdDumps();

        CompletableFuture<BackupRecord> running = manager.backupAsync(JOB);
        source.awaitDump();
        assertThat(manager.cancel(JOB)).isTrue();

        assertThatThrownBy(() -> manager.backupNow(JOB)).isInstanceOf(BackupException.Busy.class);
        source.releaseDumps();

        assertThat(running.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(BackupStatus.CANCELLED);
        assertThat(manager.isRunning(JOB)).isFalse();
        assertThat(manager.cancel(JOB)).isFalse();
    }

    @Test
    void aRestoreIsRefusedWhileTheJobIsBackingUp() throws Exception {
        start(job().destination(disk()));
        BackupRecord earlier = manager.backupNow(JOB);
        sleep(1100);
        source.holdDumps();

        CompletableFuture<BackupRecord> running = manager.backupAsync(JOB);
        source.awaitDump();

        assertThatThrownBy(() -> manager.restore(earlier.getId()))
                .isInstanceOf(BackupException.Busy.class)
                .hasMessageContaining(JOB);
        assertThat(source.restores).hasValue(0);

        source.releaseDumps();
        running.get(10, TimeUnit.SECONDS);

        manager.restore(earlier.getId());
        assertThat(source.restores).hasValue(1);
    }

    @Test
    void aBackupIsRefusedWhileTheJobIsRestoring() throws Exception {
        start(job().destination(disk()));
        BackupRecord earlier = manager.backupNow(JOB);
        source.holdRestores();

        CompletableFuture<Void> restoring = manager.restoreAsync(
                earlier.getId(), new RestoreEngine.RestoreOptions(), ProgressCallback.NOOP);
        source.awaitRestore();

        assertThat(manager.isRunning(JOB)).isTrue();
        assertThatThrownBy(() -> manager.backupNow(JOB))
                .isInstanceOf(BackupException.Busy.class)
                .hasMessageContaining("restore");

        source.releaseRestores();
        restoring.get(10, TimeUnit.SECONDS);

        sleep(1100);
        assertThat(manager.backupNow(JOB).getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    @Test
    void aQueuedRunCalledOffBeforeItStartsLeavesTheJobFree() throws Exception {
        // Found in review of PR #31: a cancelled future never runs its task, so the task's own
        // cleanup never released the job, and it stayed busy until the application restarted.
        ControlledSource invoices = new ControlledSource();
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .parallelism(1)
                .job(job().destination(disk()).build())
                .job(BackupJob.builder("invoices").source(invoices).destination(disk()).build())
                .build();
        source.holdDumps();
        CompletableFuture<BackupRecord> occupying = manager.backupAsync(JOB);
        source.awaitDump();

        // The only worker is taken, so this run waits in the queue, and is called off there.
        CompletableFuture<BackupRecord> queued = manager.backupAsync("invoices");
        assertThat(queued.cancel(false)).isTrue();

        assertThat(manager.isRunning("invoices")).isFalse();
        source.releaseDumps();
        occupying.get(10, TimeUnit.SECONDS);
        assertThat(invoices.dumps).hasValue(0);
        assertThat(manager.backupNow("invoices").getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    @Test
    void cancellingTheFutureOfARunningBackupStopsTheBackup() throws Exception {
        start(job().destination(disk()));
        source.holdDumps();
        CompletableFuture<BackupRecord> running = manager.backupAsync(JOB);
        source.awaitDump();

        assertThat(running.cancel(true)).isTrue();
        source.releaseDumps();

        waitUntil(() -> !manager.isRunning(JOB));
        assertThat(manager.history(JOB)).extracting(BackupRecord::getStatus)
                .containsExactly(BackupStatus.CANCELLED);
    }

    @Test
    void anotherJobRunsWhileOneIsBusy() throws Exception {
        ControlledSource otherSource = new ControlledSource();
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(job().destination(disk()).build())
                .job(BackupJob.builder("invoices").source(otherSource).destination(disk()).build())
                .build();
        source.holdDumps();

        CompletableFuture<BackupRecord> busy = manager.backupAsync(JOB);
        source.awaitDump();

        // backupAll goes on with the jobs it can run instead of stopping at the busy one.
        List<BackupRecord> others = manager.backupAll(ProgressCallback.NOOP);

        assertThat(others).extracting(BackupRecord::getJobName).containsExactly("invoices");
        assertThat(otherSource.dumps).hasValue(1);

        source.releaseDumps();
        assertThat(busy.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    // ------------------------------------------------------------- #8 timeout

    @Test
    void aStalledDumpFailsWhenTheJobTimesOut() {
        start(job().destination(disk()).timeout(Duration.ofSeconds(1)).maxRetries(0));
        source.holdDumps();

        long started = System.nanoTime();
        BackupRecord record = manager.backupNow(JOB);
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("Timed out after 1s");
        assertThat(seconds).isLessThan(15);
        assertThat(manager.history(JOB)).extracting(BackupRecord::getStatus)
                .containsExactly(BackupStatus.FAILED);
        assertThat(manager.isRunning(JOB)).isFalse();
        // The interrupt that freed the dump must not outlive the run on this thread.
        assertThat(Thread.currentThread().isInterrupted()).isFalse();

        source.releaseDumps();
        sleep(1100);
        assertThat(manager.backupNow(JOB).getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    @Test
    void theTimeoutCoversTheWaitBetweenRetries() {
        source.failingDumps = Integer.MAX_VALUE;
        start(job().destination(disk())
                .timeout(Duration.ofSeconds(1))
                .maxRetries(5)
                .retryDelay(Duration.ofHours(1)));

        long started = System.nanoTime();
        BackupRecord record = manager.backupNow(JOB);

        assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)).isLessThan(15);
        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("Timed out");
        assertThat(source.dumps).hasValue(1);
    }

    @Test
    void theTimeoutFreesASourceBlockedWhereItCannotLookAtTheFlag() {
        source.blockUntilFreed = true;
        start(job().destination(disk()).timeout(Duration.ofSeconds(1)).maxRetries(0));

        long started = System.nanoTime();
        BackupRecord record = manager.backupNow(JOB);
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("Timed out after 1s");
        assertThat(source.cancelActionsRun).hasValue(1);
        // Freed by its cancel action, well before the watchdog would resort to an interrupt.
        assertThat(millis).isLessThan(4_000);
    }

    @Test
    void aCancelFreesASourceBlockedWhereItCannotLookAtTheFlag() throws Exception {
        source.blockUntilFreed = true;
        start(job().destination(disk()));

        CompletableFuture<BackupRecord> running = manager.backupAsync(JOB);
        source.awaitDump();
        long started = System.nanoTime();
        assertThat(manager.cancel(JOB)).isTrue();
        BackupRecord record = running.get(10, TimeUnit.SECONDS);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.CANCELLED);
        assertThat(source.cancelActionsRun).hasValue(1);
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(3_000);
        assertThat(manager.isRunning(JOB)).isFalse();
    }

    @Test
    void aRunThatFinishesInTimeIsNotTouched() {
        start(job().destination(disk()).timeout(Duration.ofSeconds(30)));

        BackupRecord record = manager.backupNow(JOB);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    // ------------------------------------------------- #16 backup at shutdown

    @Test
    void aBackupAtShutdownThatFinishesInTimeIsKept() {
        start(job().destination(disk()));

        Optional<BackupRecord> record = manager.backupOnShutdown(JOB, Duration.ofSeconds(30));

        assertThat(record).get().extracting(BackupRecord::getStatus).isEqualTo(BackupStatus.SUCCESS);
        assertThat(manager.history(JOB)).hasSize(1);
    }

    @Test
    void aBackupAtShutdownStillGoingWhenItsWaitIsUpIsStoppedAndFails() {
        start(job().destination(disk()).maxRetries(0));
        source.holdDumps();

        long started = System.nanoTime();
        BackupRecord record = manager.backupOnShutdown(JOB, Duration.ofSeconds(1)).orElseThrow();
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage())
                .contains("Timed out after 1s: the run took longer than the time it was given");
        assertThat(seconds).isLessThan(15);
        assertThat(manager.isRunning(JOB)).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void theJobsOwnTimeoutStillAppliesWhenItIsShorter() {
        start(job().destination(disk()).timeout(Duration.ofSeconds(1)).maxRetries(0));
        source.holdDumps();

        BackupRecord record = manager.backupOnShutdown(JOB, Duration.ofMinutes(5)).orElseThrow();

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("Timed out after 1s: the run took longer than the job's timeout");
    }

    @Test
    void aJobAlreadyBackingUpIsWaitedForInsteadOfBackedUpTwice() throws Exception {
        start(job().destination(disk()));
        source.holdDumps();
        CompletableFuture<BackupRecord> running = manager.backupAsync(JOB);
        source.awaitDump();

        CompletableFuture<Optional<BackupRecord>> atShutdown = CompletableFuture.supplyAsync(
                () -> manager.backupOnShutdown(JOB, Duration.ofSeconds(30)));
        sleep(300);
        assertThat(atShutdown).as("waits for the running backup").isNotDone();
        source.releaseDumps();

        assertThat(atShutdown.get(10, TimeUnit.SECONDS)).isEmpty();
        assertThat(running.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(source.dumps).hasValue(1);
        assertThat(manager.history(JOB)).hasSize(1);
    }

    @Test
    void aRunThatOutlastsTheWaitIsLeftToFinish() throws Exception {
        start(job().destination(disk()));
        source.holdDumps();
        CompletableFuture<BackupRecord> running = manager.backupAsync(JOB);
        source.awaitDump();

        long started = System.nanoTime();
        assertThat(manager.backupOnShutdown(JOB, Duration.ofMillis(300))).isEmpty();
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(millis).isBetween(250L, 5_000L);
        assertThat(manager.isRunning(JOB)).isTrue();
        source.releaseDumps();
        assertThat(running.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    @Test
    void aBackupAtShutdownStuckAfterItsCopyIsStoredDoesNotHoldUpClosing() throws Exception {
        // The copy is stored and verified, then the destination hangs on the manifest: past the
        // point where the run's deadline stops anything.
        StallingManifests destination = new StallingManifests(temp.resolve("disk"));
        start(job().destination(destination));
        try {
            long started = System.nanoTime();
            Optional<BackupRecord> record = manager.backupOnShutdown(JOB, Duration.ofSeconds(1));
            long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started);

            assertThat(record).isEmpty();
            assertThat(seconds).isGreaterThanOrEqualTo(10).isLessThan(20);
            assertThat(destination.manifestStarted.getCount()).isZero();
            assertThat(manager.history(JOB)).extracting(BackupRecord::getStatus)
                    .containsExactly(BackupStatus.SUCCESS);
        } finally {
            destination.release();
        }
        waitUntil(() -> !manager.isRunning(JOB));
    }

    @Test
    void closingBacksUpOnlyTheJobsThatAskForIt() {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(job().destination(disk()).backupOnShutdown(Duration.ofSeconds(30)).build())
                .job(BackupJob.builder("reports").source(source).destination(disk()).build())
                .build();

        List<BackupRecord> records = manager.backupOnShutdown();

        assertThat(records).extracting(BackupRecord::getJobName).containsExactly(JOB);
        assertThat(records).extracting(BackupRecord::getStatus).containsExactly(BackupStatus.SUCCESS);
        assertThat(manager.history("reports")).isEmpty();
    }

    @Test
    void theWaitAtShutdownMustBePositive() {
        start(job().destination(disk()));

        assertThatThrownBy(() -> manager.backupOnShutdown(JOB, Duration.ZERO))
                .isInstanceOf(BackupException.Configuration.class);
        assertThatThrownBy(() -> job().backupOnShutdown(Duration.ofSeconds(-1)))
                .isInstanceOf(BackupException.Configuration.class);
        assertThat(job().destination(disk()).backupOnShutdown(null).build().isBackupOnShutdown()).isFalse();
    }

    // ----------------------------------------------- #16 catching up at start

    @Test
    void aJobWhoseLastRunFailedCatchesUpAtStart() {
        source.failingDumps = Integer.MAX_VALUE;
        startAtNine(job().destination(disk()).maxRetries(0)
                .schedule(DAILY_0230.catchUpIfMissed(Duration.ofMinutes(5))));
        assertThat(manager.backupNow(JOB).getStatus()).isEqualTo(BackupStatus.FAILED);

        manager.start();

        assertThat(manager.nextRunOf(JOB)).contains(NINE.plusMinutes(5));
    }

    @Test
    void aJobBackedUpSinceItWasDueIsNotCaughtUp() {
        startAtNine(job().destination(disk())
                .schedule(DAILY_0230.catchUpIfMissed(Duration.ofMinutes(5))));
        assertThat(manager.backupNow(JOB).getStatus()).isEqualTo(BackupStatus.SUCCESS);

        manager.start();

        assertThat(manager.nextRunOf(JOB)).contains(NINE.plusDays(1).withHour(2).withMinute(30));
    }

    // ----------------------------------------------------------------- helpers

    private static final ZonedDateTime NINE = ZonedDateTime.of(2026, 3, 10, 9, 0, 0, 0, ZoneOffset.UTC);
    private static final Schedule DAILY_0230 = Schedule.cron("0 30 2 * * *", ZoneOffset.UTC);

    /** A manager whose clock stands at 09:00, six and a half hours after the job was due. */
    private void startAtNine(BackupJob.Builder job) {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .clock(Clock.fixed(NINE.toInstant(), ZoneOffset.UTC))
                .job(job.build())
                .build();
    }

    private BackupJob.Builder job() {
        return BackupJob.builder(JOB).source(source);
    }

    private LocalStorageProvider disk() {
        return new LocalStorageProvider("disk", temp.resolve("disk"));
    }

    private void start(BackupJob.Builder job) {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(job.build())
                .build();
    }

    private static Throwable refusal(CompletableFuture<?> future) throws InterruptedException {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (java.util.concurrent.TimeoutException e) {
            throw new AssertionError("The second run was not refused; it is still going", e);
        }
        throw new AssertionError("The second run was not refused; it completed");
    }

    private static List<Path> artifactsIn(Path destination) throws IOException {
        try (var files = Files.walk(destination)) {
            return files.filter(Files::isRegularFile)
                    .filter(p -> !BackupManifest.isManifest(p.getFileName().toString()))
                    .toList();
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as("reached within 10 s").isNegative();
            Thread.sleep(20);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * A source the test steers: it can be told to fail, to fail validation, or to stop inside
     * a dump or a restore until released. While stopped it ignores cancellation, as a dump
     * waiting on a locked table would.
     */
    static final class ControlledSource implements BackupSource {

        final AtomicInteger validations = new AtomicInteger();
        final AtomicInteger dumps = new AtomicInteger();
        final AtomicInteger restores = new AtomicInteger();
        final AtomicInteger cancelActionsRun = new AtomicInteger();
        volatile boolean invalid;
        volatile int failingDumps;
        /** Block like a socket read: deaf to the flag and to interrupts, freed only by its cancel action. */
        volatile boolean blockUntilFreed;

        private volatile CountDownLatch dumpGate;
        private volatile CountDownLatch restoreGate;
        private final Semaphore dumpEntered = new Semaphore(0);
        private final Semaphore restoreEntered = new Semaphore(0);

        @Override
        public String type() {
            return "controlled";
        }

        @Override
        public void validate() {
            validations.incrementAndGet();
            if (invalid) {
                throw new BackupException.Configuration("the source is misconfigured");
            }
        }

        @Override
        public void dump(BackupContext ctx, OutputStream out) throws Exception {
            int attempt = dumps.incrementAndGet();
            dumpEntered.release();
            if (blockUntilFreed) {
                CountDownLatch freed = new CountDownLatch(1);
                try (BackupContext.CancelRegistration onCancel = ctx.onCancel(() -> {
                    cancelActionsRun.incrementAndGet();
                    freed.countDown();
                })) {
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                    while (freed.getCount() > 0 && System.nanoTime() < deadline) {
                        try {
                            freed.await(100, TimeUnit.MILLISECONDS);
                        } catch (InterruptedException ignored) {
                            // A blocked socket read does not notice interrupts either.
                        }
                    }
                }
                throw new IOException("the connection was closed under the dump");
            }
            CountDownLatch gate = dumpGate;
            if (gate != null) {
                gate.await();
            }
            if (attempt <= failingDumps) {
                throw new IOException("the database is unreachable");
            }
            out.write(PAYLOAD);
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) throws Exception {
            restoreEntered.release();
            CountDownLatch gate = restoreGate;
            if (gate != null) {
                gate.await();
            }
            if (!java.util.Arrays.equals(in.readAllBytes(), PAYLOAD)) {
                throw new IOException("restored the wrong bytes");
            }
            restores.incrementAndGet();
        }

        void holdDumps() {
            dumpGate = new CountDownLatch(1);
        }

        void releaseDumps() {
            CountDownLatch gate = dumpGate;
            dumpGate = null;
            if (gate != null) {
                gate.countDown();
            }
        }

        void awaitDump() throws InterruptedException {
            assertThat(dumpEntered.tryAcquire(10, TimeUnit.SECONDS)).as("a dump started").isTrue();
        }

        void holdRestores() {
            restoreGate = new CountDownLatch(1);
        }

        void releaseRestores() {
            CountDownLatch gate = restoreGate;
            restoreGate = null;
            if (gate != null) {
                gate.countDown();
            }
        }

        void awaitRestore() throws InterruptedException {
            assertThat(restoreEntered.tryAcquire(10, TimeUnit.SECONDS)).as("a restore started").isTrue();
        }

        void releaseEverything() {
            releaseDumps();
            releaseRestores();
        }
    }

    /** A local folder that stores artifacts but hangs on a manifest until released. */
    static final class StallingManifests implements StorageProvider {

        final CountDownLatch manifestStarted = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);
        private final LocalStorageProvider disk;

        StallingManifests(Path folder) {
            this.disk = new LocalStorageProvider("stalling", folder);
        }

        void release() {
            released.countDown();
        }

        @Override
        public String name() {
            return disk.name();
        }

        @Override
        public void init() throws IOException {
            disk.init();
        }

        @Override
        public String store(Path localFile, String remotePath, ProgressCallback progress) throws IOException {
            if (BackupManifest.isManifest(remotePath)) {
                manifestStarted.countDown();
                try {
                    released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted while storing the manifest", e);
                }
            }
            return disk.store(localFile, remotePath, progress);
        }

        @Override
        public void fetch(String remotePath, Path localTarget, ProgressCallback progress) throws IOException {
            disk.fetch(remotePath, localTarget, progress);
        }

        @Override
        public boolean exists(String remotePath) throws IOException {
            return disk.exists(remotePath);
        }

        @Override
        public void delete(String remotePath) throws IOException {
            disk.delete(remotePath);
        }

        @Override
        public List<RemoteEntry> list(String prefix) throws IOException {
            return disk.list(prefix);
        }
    }

    /** A local folder that rejects the first {@code failures} artifacts it is given. */
    static final class FlakyDestination implements StorageProvider {

        final AtomicInteger artifactStores = new AtomicInteger();
        private final String name;
        private final LocalStorageProvider disk;
        private volatile int failuresLeft;

        FlakyDestination(String name, Path folder, int failures) {
            this.name = name;
            this.disk = new LocalStorageProvider(name, folder);
            this.failuresLeft = failures;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void init() throws IOException {
            disk.init();
        }

        @Override
        public String store(Path localFile, String remotePath, ProgressCallback progress) throws IOException {
            if (!BackupManifest.isManifest(remotePath)) {
                artifactStores.incrementAndGet();
                if (failuresLeft > 0) {
                    failuresLeft--;
                    throw new IOException("the NAS is switched off");
                }
            }
            return disk.store(localFile, remotePath, progress);
        }

        @Override
        public void fetch(String remotePath, Path localTarget, ProgressCallback progress) throws IOException {
            disk.fetch(remotePath, localTarget, progress);
        }

        @Override
        public boolean exists(String remotePath) throws IOException {
            return disk.exists(remotePath);
        }

        @Override
        public void delete(String remotePath) throws IOException {
            disk.delete(remotePath);
        }

        @Override
        public List<RemoteEntry> list(String prefix) throws IOException {
            return disk.list(prefix);
        }
    }
}
