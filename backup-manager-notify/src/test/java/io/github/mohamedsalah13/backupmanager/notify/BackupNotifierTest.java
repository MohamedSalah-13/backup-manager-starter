package io.github.mohamedsalah13.backupmanager.notify;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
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
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the notifier sends, judged against real backups through a real manager. */
@Timeout(120)
class BackupNotifierTest {

    @TempDir
    Path temp;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-01T02:00:00Z"));
    private final SwitchSource source = new SwitchSource();
    private final RecordingChannel channel = new RecordingChannel("recording");
    private final List<AutoCloseable> open = new ArrayList<>();

    @AfterEach
    void closeAll() throws Exception {
        for (int i = open.size() - 1; i >= 0; i--) {
            open.get(i).close();
        }
    }

    private BackupManager manager(StorageProvider... destinations) {
        BackupJob.Builder job = BackupJob.builder("erp").source(source).maxRetries(0);
        if (destinations.length == 0) {
            job.destination(new LocalStorageProvider("disk", temp.resolve("backups")));
        }
        for (StorageProvider destination : destinations) {
            job.destination(destination);
        }
        BackupManager manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .clock(clock)
                .job(job.build())
                .build();
        open.add(manager);
        return manager;
    }

    private BackupNotifier.Builder notifier(BackupManager manager) {
        return BackupNotifier.builder(manager)
                .channel(channel)
                .locale(Locale.ENGLISH)
                .zone(ZoneOffset.UTC)
                .origin("shop-1")
                .retryDelay(Duration.ZERO)
                .clock(clock);
    }

    private BackupNotifier started(BackupNotifier.Builder builder) {
        BackupNotifier notifier = builder.build();
        notifier.start();
        open.add(notifier);
        return notifier;
    }

    /** Checks for staleness once what is queued has been sent, as the notifier's own thread would. */
    private static void check(BackupNotifier notifier) throws Exception {
        notifier.awaitQueued();
        notifier.checkStaleness();
    }

    private BackupRecord run(BackupManager manager) {
        clock.advance(Duration.ofMinutes(1));
        return manager.backupNow("erp", BackupType.FULL, ProgressCallback.NOOP);
    }

    @Test
    void aFailureIsReportedWithItsError() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager));
        source.failing = true;

        BackupRecord record = run(manager);
        notifier.awaitQueued();

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        Notification sent = channel.next();
        assertThat(sent.event()).isEqualTo(NotificationEvent.FAILED);
        assertThat(sent.jobName()).isEqualTo("erp");
        assertThat(sent.origin()).isEqualTo("shop-1");
        assertThat(sent.record().getId()).isEqualTo(record.getId());
        assertThat(sent.subject()).isEqualTo("Backup failed: erp");
        assertThat(sent.text()).startsWith("The backup of erp on shop-1 failed at ")
                .contains("Error: IOException: The database refused the connection");
        assertThat(channel.received).isEmpty();
    }

    @Test
    void aBackupThatFailsItsRestoreTestIsReportedAndOneThatPassesIsNot() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager));
        BackupRecord record = run(manager);

        manager.testLatestRestore("erp", ProgressCallback.NOOP);
        notifier.awaitQueued();
        assertThat(channel.received).as("a test that passed").isEmpty();

        Path artifact = Path.of(record.getLocations().get(0).getPath());
        byte[] bytes = Files.readAllBytes(artifact);
        bytes[bytes.length - 1] ^= 0x5A;
        Files.write(artifact, bytes);
        clock.advance(Duration.ofDays(3));
        manager.testLatestRestore("erp", ProgressCallback.NOOP);
        notifier.awaitQueued();

        Notification sent = channel.next();
        assertThat(sent.event()).isEqualTo(NotificationEvent.RESTORE_TEST_FAILED);
        assertThat(sent.subject()).isEqualTo("Restore test failed: erp");
        assertThat(sent.text()).startsWith("The backup of erp on shop-1 taken at ")
                .contains("did not restore when it was tested at ")
                .contains("Error: ").contains("Checksum mismatch");
        assertThat(sent.record().getId()).isEqualTo(record.getId());
        assertThat(sent.record().getRestoreTest().passed()).isFalse();
        assertThat(new String(new WebhookChannel(java.net.URI.create("https://hooks.example.com/x")).body(sent),
                StandardCharsets.UTF_8))
                .as("the webhook carries the test").contains("\"restoreTest\":{").contains("\"passed\":false");
        assertThat(channel.received).isEmpty();
    }

    @Test
    void theFirstSuccessAfterAFailureIsARecoveryAndTheNextIsNothing() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager));

        run(manager);
        notifier.awaitQueued();
        assertThat(channel.received).as("a success after a success, or after nothing").isEmpty();

        source.failing = true;
        run(manager);
        source.failing = false;
        run(manager);
        run(manager);
        notifier.awaitQueued();

        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);
        Notification recovered = channel.next();
        assertThat(recovered.event()).isEqualTo(NotificationEvent.RECOVERED);
        assertThat(recovered.subject()).isEqualTo("Backup working again: erp");
        assertThat(recovered.text()).doesNotContain("Error");
        assertThat(channel.received).isEmpty();
    }

    @Test
    void aRecoveryIsJudgedFromTheCatalogSoItHoldsAcrossARestart() throws Exception {
        BackupManager first = manager();
        source.failing = true;
        run(first);
        first.close();
        open.remove(first);

        source.failing = false;
        BackupManager second = manager();
        BackupNotifier notifier = started(notifier(second));
        run(second);
        notifier.awaitQueued();

        assertThat(channel.next().event()).isEqualTo(NotificationEvent.RECOVERED);
    }

    @Test
    void aRecoveryIsSeenEvenThoughRetentionDropsTheFailedRunFirst() throws Exception {
        // Keeping one backup, the success prunes the failure before it as it ends, before its event.
        BackupManager manager = manager();
        manager.registerJob(BackupJob.builder("erp").source(source).maxRetries(0)
                .retention(io.github.mohamedsalah13.backupmanager.core.model.RetentionRule.keepLast(1))
                .destination(new LocalStorageProvider("disk", temp.resolve("backups"))).build());
        BackupNotifier notifier = started(notifier(manager));
        run(manager);
        source.failing = true;
        run(manager);
        source.failing = false;
        run(manager);
        notifier.awaitQueued();

        assertThat(manager.history("erp")).extracting(BackupRecord::getStatus).containsOnly(BackupStatus.SUCCESS);
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.RECOVERED);
    }

    @Test
    void aCancelledRunIsPassedOverWhenLookingForTheRunBefore() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager));
        source.failing = true;
        run(manager);
        BackupRecord cancelled = new BackupRecord();
        cancelled.setJobName("erp");
        cancelled.setStatus(BackupStatus.CANCELLED);
        cancelled.setStartedAt(clock.advance(Duration.ofMinutes(1)));
        manager.getCatalog().save(cancelled);
        source.failing = false;

        run(manager);
        notifier.awaitQueued();

        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.RECOVERED);
    }

    @Test
    void aRunStoredOnSomeDestinationsOnlyNamesTheOnesThatRefused() throws Exception {
        BackupManager manager = manager(new LocalStorageProvider("nas", temp.resolve("nas")), new Refusing("cloud"));
        BackupNotifier notifier = started(notifier(manager));

        BackupRecord record = run(manager);
        notifier.awaitQueued();

        assertThat(record.getStatus()).isEqualTo(BackupStatus.PARTIAL);
        Notification sent = channel.next();
        assertThat(sent.event()).isEqualTo(NotificationEvent.PARTIAL);
        assertThat(sent.subject()).isEqualTo("Backup stored only in part: erp");
        assertThat(sent.text()).contains("Not stored on cloud: ").contains("The bucket is full");

        // A full success after a partial one is a recovery.
        manager.registerJob(BackupJob.builder("erp").source(source).maxRetries(0)
                .destination(new LocalStorageProvider("nas", temp.resolve("nas"))).build());
        run(manager);
        notifier.awaitQueued();
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.RECOVERED);
    }

    @Test
    void onlyTheChosenEventsAreSent() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager).events(NotificationEvent.RECOVERED));
        source.failing = true;
        run(manager);
        source.failing = false;
        run(manager);
        notifier.awaitQueued();

        assertThat(channel.next().event()).isEqualTo(NotificationEvent.RECOVERED);
        assertThat(channel.received).isEmpty();
        assertThat(notifier.getEvents()).containsExactly(NotificationEvent.RECOVERED);
    }

    @Test
    void aJobWithoutARecentSuccessIsReportedOnceUntilItHasOneAgain() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager).staleAfter(Duration.ofHours(26)));
        BackupRecord good = run(manager);

        clock.advance(Duration.ofHours(25));
        check(notifier);
        notifier.awaitQueued();
        assertThat(channel.received).isEmpty();

        clock.advance(Duration.ofHours(2));
        check(notifier);
        check(notifier);
        notifier.awaitQueued();
        Notification stale = channel.next();
        assertThat(stale.event()).isEqualTo(NotificationEvent.STALE);
        assertThat(stale.lastSuccess()).isEqualTo(good.getStartedAt());
        assertThat(stale.subject()).isEqualTo("No recent backup: erp");
        assertThat(stale.text()).isEqualTo("There has been no successful backup of erp on shop-1 since "
                + NotificationTexts.forLocale(Locale.ENGLISH).withZone(ZoneOffset.UTC).dateTime(good.getStartedAt())
                + ", 27 hours ago.");
        assertThat(channel.received).as("reported once").isEmpty();

        // Failures do not end it; a success does, and the job can then go stale again.
        source.failing = true;
        run(manager);
        source.failing = false;
        check(notifier);
        run(manager);
        check(notifier);
        clock.advance(Duration.ofDays(3));
        check(notifier);
        notifier.awaitQueued();

        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.RECOVERED);
        Notification again = channel.next();
        assertThat(again.event()).isEqualTo(NotificationEvent.STALE);
        assertThat(again.text()).endsWith(", 3 days ago.");
        assertThat(channel.received).isEmpty();
    }

    @Test
    void aJobThatNeverSucceededCountsFromWhenTheNotifierStarted() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager).staleAfter(Duration.ofHours(1)));

        clock.advance(Duration.ofMinutes(90));
        check(notifier);
        notifier.awaitQueued();

        Notification stale = channel.next();
        assertThat(stale.lastSuccess()).isNull();
        assertThat(stale.text()).contains("since the notifications began watching it at").endsWith(", 1 hour ago.");
    }

    @Test
    void aDisabledJobOrOneLeftOutIsNotChecked() throws Exception {
        BackupManager manager = manager();
        manager.registerJob(BackupJob.builder("archive").source(source).enabled(false)
                .destination(new LocalStorageProvider("disk", temp.resolve("archive"))).build());
        manager.registerJob(BackupJob.builder("logs").source(source)
                .destination(new LocalStorageProvider("disk", temp.resolve("logs"))).build());
        BackupNotifier notifier = started(notifier(manager).staleAfter(Duration.ofHours(1))
                .staleAfter("logs", Duration.ZERO).staleAfter("erp", Duration.ofDays(2)));

        clock.advance(Duration.ofHours(3));
        check(notifier);
        notifier.awaitQueued();
        assertThat(channel.received).isEmpty();
        assertThat(notifier.staleAfter("archive")).contains(Duration.ofHours(1));
        assertThat(notifier.staleAfter("logs")).isEmpty();
        assertThat(notifier.staleAfter("erp")).contains(Duration.ofDays(2));

        clock.advance(Duration.ofDays(2));
        check(notifier);
        notifier.awaitQueued();
        assertThat(channel.next().jobName()).isEqualTo("erp");
        assertThat(channel.received).isEmpty();
    }

    @Test
    void aSlowChannelDoesNotHoldUpTheBackup() throws Exception {
        BackupManager manager = manager();
        channel.hold = new CountDownLatch(1);
        BackupNotifier notifier = started(notifier(manager));
        source.failing = true;

        long started = System.nanoTime();
        BackupRecord record = run(manager);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(channel.received).as("the run returned while the channel is still held").isEmpty();

        channel.hold.countDown();
        notifier.awaitQueued();
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);
    }

    @Test
    void aChannelThatFailsIsTriedOnceMoreAndTheOthersStillGetIt() throws Exception {
        BackupManager manager = manager();
        RecordingChannel broken = new RecordingChannel("broken");
        broken.failures.set(5);
        RecordingChannel flaky = new RecordingChannel("flaky");
        flaky.failures.set(1);
        BackupNotifier notifier = started(notifier(manager).channel(broken).channel(flaky));
        source.failing = true;

        run(manager);
        notifier.awaitQueued();
        notifier.awaitQueued();

        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);
        assertThat(flaky.next().event()).as("delivered on its second try").isEqualTo(NotificationEvent.FAILED);
        assertThat(broken.attempts.get()).as("one try and one retry, then given up").isEqualTo(2);
        assertThat(broken.received).isEmpty();
    }

    @Test
    void closingSendsWhatIsQueuedAndThenStopsListening() throws Exception {
        BackupManager manager = manager();
        channel.delay = Duration.ofMillis(300);
        BackupNotifier notifier = notifier(manager).build();
        notifier.start();
        source.failing = true;
        run(manager);

        notifier.close();
        assertThat(channel.next().event()).isEqualTo(NotificationEvent.FAILED);

        run(manager);
        Thread.sleep(200);
        assertThat(channel.received).as("not listening any more").isEmpty();
        assertThat(notifier.isStarted()).isFalse();
    }

    @Test
    void aTestNotificationSaysHowEachChannelWent() {
        BackupManager manager = manager();
        RecordingChannel broken = new RecordingChannel("broken");
        broken.failures.set(1);
        BackupNotifier notifier = notifier(manager).channel(broken).build();

        List<BackupNotifier.TestResult> results = notifier.sendTest();

        assertThat(results).extracting(BackupNotifier.TestResult::channel).containsExactly("recording", "broken");
        assertThat(results.get(0).delivered()).isTrue();
        assertThat(results.get(1).delivered()).isFalse();
        assertThat(results.get(1).error()).isEqualTo("refused on purpose");
        Notification test = channel.received.poll();
        assertThat(test.event()).isEqualTo(NotificationEvent.TEST);
        assertThat(test.text()).isEqualTo("This channel receives the backup notifications of shop-1.");
    }

    @Test
    void theNotificationsCanBeInArabic() throws Exception {
        BackupManager manager = manager();
        BackupNotifier notifier = started(notifier(manager).locale(Locale.forLanguageTag("ar"))
                .zone(ZoneId.of("Africa/Cairo")).staleAfter(Duration.ofHours(1)));
        source.failing = true;
        run(manager);
        clock.advance(Duration.ofHours(3));
        check(notifier);
        notifier.awaitQueued();

        Notification failed = channel.next();
        assertThat(failed.subject()).isEqualTo("فشل النسخ الاحتياطي: erp");
        assertThat(failed.text()).startsWith("فشلت النسخة الاحتياطية لـ erp على shop-1 في ")
                .contains("الخطأ: IOException: The database refused the connection")
                .containsPattern("[٠-٩]");
        Notification stale = channel.next();
        assertThat(stale.subject()).isEqualTo("لا توجد نسخة احتياطية حديثة: erp");
        assertThat(stale.text()).endsWith("أي منذ ٣ ساعات.");
    }

    @Test
    void aNotifierNeedsAChannel() {
        BackupManager manager = manager();
        assertThatThrownBy(() -> BackupNotifier.builder(manager).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("channel");
    }

    // ------------------------------------------------------------------ helpers

    static final class MutableClock extends Clock {

        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        synchronized Instant advance(Duration by) {
            now = now.plus(by);
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    /** Dumps a few bytes, or refuses the way an unreachable database does. */
    static final class SwitchSource implements BackupSource {

        volatile boolean failing;

        @Override
        public String type() {
            return "test";
        }

        @Override
        public void dump(BackupContext ctx, OutputStream out) throws Exception {
            if (failing) {
                throw new IOException("The database refused the connection");
            }
            out.write("rows".getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) throws Exception {
            in.readAllBytes();
        }
    }

    /** A destination that refuses every artifact. */
    static final class Refusing implements StorageProvider {

        private final String name;

        Refusing(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String store(Path localFile, String remotePath, ProgressCallback progress) throws IOException {
            throw new IOException("The bucket is full");
        }

        @Override
        public void fetch(String remotePath, Path localTarget, ProgressCallback progress) throws IOException {
            throw new java.io.FileNotFoundException(remotePath);
        }

        @Override
        public boolean exists(String remotePath) {
            return false;
        }

        @Override
        public void delete(String remotePath) {
        }

        @Override
        public List<RemoteEntry> list(String prefix) {
            return List.of();
        }
    }

    static final class RecordingChannel implements NotificationChannel {

        private final String name;
        final BlockingQueue<Notification> received = new LinkedBlockingQueue<>();
        final AtomicInteger failures = new AtomicInteger();
        final AtomicInteger attempts = new AtomicInteger();
        volatile CountDownLatch hold;
        volatile Duration delay;

        RecordingChannel(String name) {
            this.name = name;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public void send(Notification notification) throws IOException {
            attempts.incrementAndGet();
            try {
                if (hold != null) {
                    hold.await(30, TimeUnit.SECONDS);
                }
                if (delay != null) {
                    Thread.sleep(delay.toMillis());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
            if (failures.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new IOException("refused on purpose");
            }
            received.add(notification);
        }

        Notification next() throws InterruptedException {
            Notification n = received.poll(20, TimeUnit.SECONDS);
            assertThat(n).as("a notification through " + name).isNotNull();
            return n;
        }
    }
}
