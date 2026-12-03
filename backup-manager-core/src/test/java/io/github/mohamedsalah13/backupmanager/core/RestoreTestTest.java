package io.github.mohamedsalah13.backupmanager.core;

import io.github.mohamedsalah13.backupmanager.core.api.BackupListener;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Testing that backups restore: on request, on a schedule, and what is kept of each test. */
@Timeout(60)
class RestoreTestTest {

    @TempDir
    Path temp;

    private Path sourceDir;
    private Path backupDir;
    private Path restoreTarget;
    private BackupManager manager;
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final List<RestoreTest> announced = new CopyOnWriteArrayList<>();

    private final BackupListener recorder = new BackupListener() {
        @Override
        public void onRestoreStarted(BackupRecord record) {
            events.add("restoreStarted");
        }

        @Override
        public void onRestoreCompleted(BackupRecord record) {
            events.add("restoreCompleted");
        }

        @Override
        public void onRestoreFailed(BackupRecord record, Throwable error) {
            events.add("restoreFailed");
        }

        @Override
        public void onRestoreTested(BackupRecord record, RestoreTest result) {
            events.add("restoreTested");
            assertThat(record.getRestoreTest()).as("the record carries the result").isEqualTo(result);
            announced.add(result);
        }
    };

    @BeforeEach
    void setUp() throws IOException {
        sourceDir = Files.createDirectories(temp.resolve("source"));
        backupDir = Files.createDirectories(temp.resolve("backups"));
        restoreTarget = temp.resolve("restored");
        Files.writeString(sourceDir.resolve("invoices.txt"), "invoice data\n".repeat(500));
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    private BackupJob.Builder job() {
        return BackupJob.builder("files")
                .source(new FileSystemBackupSource(sourceDir).restoreTo(restoreTarget))
                .destination(new LocalStorageProvider("disk", backupDir))
                .encryptWithPassword("pw");
    }

    private BackupManager manager(BackupJob job) {
        return manager(job, Clock.systemUTC());
    }

    private BackupManager manager(BackupJob job, Clock clock) {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("state"))
                .clock(clock)
                .job(job)
                .listener(recorder)
                .build();
        return manager;
    }

    private BackupRecord stored(String id) {
        return manager.getCatalog().findById(id).orElseThrow();
    }

    @Test
    void aPassedTestIsKeptOnTheBackupAndAnnouncedButIsNoRestore() {
        manager(job().build());
        BackupRecord backup = manager.backupNow("files");

        RestoreTest result = manager.testLatestRestore("files", ProgressCallback.NOOP).orElseThrow();

        assertThat(result.passed()).isTrue();
        assertThat(result.method()).isEqualTo(RestoreTest.Method.READ);
        assertThat(result.error()).isNull();
        assertThat(stored(backup.getId()).getRestoreTest()).isEqualTo(result);
        assertThat(manager.lastRestoreTest("files")).contains(result);
        assertThat(manager.status().get("files").lastRestoreTest()).isEqualTo(result);
        assertThat(events).as("a test changes no data, so it fires no restore event")
                .containsExactly("restoreTested");
        assertThat(restoreTarget).doesNotExist();
    }

    @Test
    void aDamagedBackupFailsItsTestAndTheReasonIsKept() throws IOException {
        manager(job().build());
        BackupRecord backup = manager.backupNow("files");
        Path artifact = Path.of(backup.getLocations().get(0).getPath());
        byte[] bytes = Files.readAllBytes(artifact);
        bytes[bytes.length / 2] ^= 0x5A;
        Files.write(artifact, bytes);

        RestoreTest result = manager.testLatestRestore("files", ProgressCallback.NOOP).orElseThrow();

        assertThat(result.passed()).isFalse();
        assertThat(result.error()).contains("Checksum mismatch");
        assertThat(stored(backup.getId()).getRestoreTest()).isEqualTo(result);
        assertThat(announced).containsExactly(result);
        assertThat(manager.testRestore(backup.getId(), ProgressCallback.NOOP))
                .as("the older boolean form gives the same answer").isFalse();
    }

    @Test
    void aJobWithNoBackupHasNothingToTest() {
        manager(job().build());

        assertThat(manager.testLatestRestore("files", ProgressCallback.NOOP)).isEmpty();
        assertThat(manager.lastRestoreTest("files")).isEmpty();
        assertThat(events).isEmpty();
    }

    @Test
    void theResultIsKeptInTheCatalogFile() {
        manager(job().build());
        BackupRecord backup = manager.backupNow("files");
        RestoreTest result = manager.testLatestRestore("files", ProgressCallback.NOOP).orElseThrow();
        manager.close();

        manager(job().build());

        assertThat(stored(backup.getId()).getRestoreTest()).isEqualTo(result);
    }

    @Test
    void scratchFallsBackToReadingForASourceWithNoScratchTarget() {
        manager(job().restoreTest(Schedule.manual(), RestoreTest.Method.SCRATCH).build());
        manager.backupNow("files");

        RestoreTest result = manager.testLatestRestore("files", ProgressCallback.NOOP).orElseThrow();

        assertThat(result.passed()).isTrue();
        assertThat(result.method()).as("says what was really done").isEqualTo(RestoreTest.Method.READ);
        assertThat(restoreTarget).doesNotExist();
    }

    @Test
    void scratchRestoresIntoTheSourcesScratchTargetAndRemovesItHoweverItEnds() throws IOException {
        ScratchFiles source = new ScratchFiles(sourceDir, restoreTarget);
        manager(job().source(source).restoreTest(Schedule.manual(), RestoreTest.Method.SCRATCH).build());
        BackupRecord backup = manager.backupNow("files");

        RestoreTest passed = manager.testLatestRestore("files", ProgressCallback.NOOP).orElseThrow();

        assertThat(passed.passed()).isTrue();
        assertThat(passed.method()).isEqualTo(RestoreTest.Method.SCRATCH);
        assertThat(source.restoredIntoScratch).as("really restored, not read through").containsExactly(true);
        assertThat(source.dropped).hasSize(1);
        assertThat(Path.of(source.dropped.get(0))).doesNotExist();
        assertThat(restoreTarget).as("the real target is left alone").doesNotExist();

        Path artifact = Path.of(backup.getLocations().get(0).getPath());
        byte[] bytes = Files.readAllBytes(artifact);
        bytes[bytes.length / 2] ^= 0x5A;
        Files.write(artifact, bytes);

        RestoreTest failed = manager.testLatestRestore("files", ProgressCallback.NOOP).orElseThrow();

        assertThat(failed.passed()).isFalse();
        assertThat(failed.method()).isEqualTo(RestoreTest.Method.SCRATCH);
        assertThat(source.dropped).as("removed after a failure too").hasSize(2);
    }

    @Test
    void aTestDoesNotHoldUpTheJobAndABackupDeletedDuringItStaysDeleted() throws Exception {
        HoldingDisk disk = new HoldingDisk(backupDir);
        manager(BackupJob.builder("files")
                .source(new FileSystemBackupSource(sourceDir).restoreTo(restoreTarget))
                .destination(disk)
                .build());
        BackupRecord backup = manager.backupNow("files");

        disk.holdNextFetch();
        CompletableFuture<Optional<RestoreTest>> test = CompletableFuture.supplyAsync(
                () -> manager.testLatestRestore("files", ProgressCallback.NOOP));
        assertThat(disk.fetching.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(manager.isRunning("files")).as("a test does not claim the job").isFalse();
        Thread.sleep(1100); // a new artifact name
        assertThat(manager.backupNow("files").getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(manager.deleteBackup(backup.getId())).isTrue();

        disk.release.countDown();
        RestoreTest result = test.get(30, TimeUnit.SECONDS).orElseThrow();

        assertThat(result.passed()).as("its file was deleted under it").isFalse();
        assertThat(manager.getCatalog().findById(backup.getId()))
                .as("the result does not bring the deleted backup back").isEmpty();
        assertThat(announced).as("a result that may be wrong is not announced").isEmpty();
    }

    @Test
    void aScheduledTestRunsOnItsOwn() throws Exception {
        CountDownLatch tested = new CountDownLatch(1);
        manager(job().restoreTest(Schedule.every(Duration.ofHours(1), Duration.ofMillis(200))).build());
        manager.addListener(new BackupListener() {
            @Override
            public void onRestoreTested(BackupRecord record, RestoreTest result) {
                tested.countDown();
            }
        });
        manager.backupNow("files");

        manager.start();

        assertThat(tested.await(20, TimeUnit.SECONDS)).isTrue();
        assertThat(manager.lastRestoreTest("files")).hasValueSatisfying(r -> assertThat(r.passed()).isTrue());
    }

    @Test
    void aMissedTestIsCaughtUpFromTheCatalog() {
        ZonedDateTime now = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, ZoneOffset.UTC); // a Thursday
        Clock clock = Clock.fixed(now.toInstant(), ZoneOffset.UTC);
        Schedule weekly = Schedule.cron("0 0 4 * * SUN", ZoneOffset.UTC).catchUpIfMissed(true);
        BackupJob job = job().restoreTest(weekly).build();
        manager(job, clock);
        manager.backupNow("files");

        manager.start();

        assertThat(manager.nextRestoreTestOf("files")).as("never tested, so a test is due now")
                .contains(now.plusMinutes(1));
        assertThat(manager.nextRunOf("files")).as("the backups have no schedule of their own").isEmpty();

        manager.testLatestRestore("files", ProgressCallback.NOOP);
        manager.registerJob(job);

        assertThat(manager.nextRestoreTestOf("files")).as("tested now, so the next is on Sunday")
                .contains(ZonedDateTime.of(2026, 12, 6, 4, 0, 0, 0, ZoneOffset.UTC));
        assertThat(manager.lastRestoreTest("files").map(RestoreTest::testedAt))
                .as("dated by the manager's clock").contains(Instant.from(now));
    }

    @Test
    void aJobWithoutARestoreTestScheduleIsNeverTestedOnItsOwn() {
        manager(job().build());
        manager.start();

        assertThat(manager.nextRestoreTestOf("files")).isEmpty();
    }

    /** A file source whose restore test restores into a folder in the test's own directory. */
    private static final class ScratchFiles extends FileSystemBackupSource {

        final List<Boolean> restoredIntoScratch = new CopyOnWriteArrayList<>();
        final List<String> dropped = new CopyOnWriteArrayList<>();

        ScratchFiles(Path root, Path restoreTo) {
            super(root);
            restoreTo(restoreTo);
        }

        @Override
        public Optional<String> scratchTarget(Path workDir) {
            return Optional.of(workDir.resolve("scratch").toString());
        }

        @Override
        public void dropScratchTarget(String target) throws Exception {
            restoredIntoScratch.add(Files.exists(Path.of(target, "source", "invoices.txt")));
            dropped.add(target);
            io.github.mohamedsalah13.backupmanager.core.util.FileNames.deleteQuietly(Path.of(target));
        }
    }

    /** A local destination that can hold its next fetch until released. */
    private static final class HoldingDisk extends LocalStorageProvider {

        final CountDownLatch fetching = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private volatile boolean holdNext;

        HoldingDisk(Path root) {
            super("disk", root);
        }

        void holdNextFetch() {
            holdNext = true;
        }

        @Override
        public void fetch(String remotePath, Path localTarget, ProgressCallback progress) throws IOException {
            if (holdNext) {
                holdNext = false;
                fetching.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            super.fetch(remotePath, localTarget, progress);
        }
    }
}
