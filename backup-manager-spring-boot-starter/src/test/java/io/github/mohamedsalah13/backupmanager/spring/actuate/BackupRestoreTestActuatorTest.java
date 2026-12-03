package io.github.mohamedsalah13.backupmanager.spring.actuate;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** What Actuator says about restore tests: the endpoint shows them, health fails on one. */
class BackupRestoreTestActuatorTest {

    @TempDir
    Path temp;

    private final RefusingSource source = new RefusingSource();
    private BackupManager manager;

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    private BackupManager start(Schedule restoreTests) {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder("orders")
                        .source(source)
                        .destination(new LocalStorageProvider("disk", temp.resolve("disk")))
                        .restoreTest(restoreTests)
                        .build())
                .build();
        manager.start();
        return manager;
    }

    @Test
    void aFailedRestoreTestTakesHealthDownUntilATestPasses() {
        start(Schedule.manual());
        BackupRecord backup = manager.backupNow("orders");
        assertThat(backup.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        BackupHealthIndicator health = new BackupHealthIndicator(manager, Duration.ofDays(2));
        assertThat(health.health().getStatus()).isEqualTo(Status.UP);

        source.refuse = true;
        assertThat(manager.testLatestRestore("orders", ProgressCallback.NOOP)).get()
                .extracting(RestoreTest::passed).isEqualTo(false);

        Health down = health.health();
        assertThat(down.getStatus()).isEqualTo(Status.DOWN);
        Map<String, Object> job = map(down.getDetails().get("orders"));
        assertThat((String) job.get("health"))
                .startsWith("the last restore test failed")
                .contains("the payload is unreadable");
        assertThat(map(job.get("lastRestoreTest")))
                .containsEntry("passed", false)
                .containsEntry("method", RestoreTest.Method.READ)
                .containsKey("error");

        source.refuse = false;
        assertThat(manager.testLatestRestore("orders", ProgressCallback.NOOP)).get()
                .extracting(RestoreTest::passed).isEqualTo(true);

        Health up = health.health();
        assertThat(up.getStatus()).isEqualTo(Status.UP);
        assertThat(map(map(up.getDetails().get("orders")).get("lastRestoreTest")))
                .containsEntry("passed", true)
                .doesNotContainKey("error");
    }

    @Test
    void theEndpointShowsTheLatestTestTheNextOneAndTheTestOfEachBackup() {
        start(Schedule.cron("0 0 4 * * SUN"));
        BackupRecord backup = manager.backupNow("orders");
        BackupEndpoint endpoint = new BackupEndpoint(manager);

        Map<String, Object> untested = map(endpoint.jobs().get("orders"));
        assertThat(untested).doesNotContainKey("lastRestoreTest").containsKey("nextRestoreTest");

        manager.testRestore(backup.getId(), RestoreTest.Method.READ, ProgressCallback.NOOP);

        Map<String, Object> tested = map(endpoint.jobs().get("orders"));
        assertThat(map(tested.get("lastRestoreTest"))).containsEntry("passed", true);

        List<?> history = (List<?>) endpoint.jobHistory("orders").get("backups");
        assertThat(map(map(history.get(0)).get("restoreTest")))
                .containsEntry("passed", true)
                .containsEntry("method", RestoreTest.Method.READ)
                .containsKey("testedAt");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        assertThat(value).isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    /** Writes a payload, and when told to, refuses to read one back. */
    private static final class RefusingSource implements BackupSource {

        volatile boolean refuse;

        @Override
        public String type() {
            return "refusing";
        }

        @Override
        public void dump(BackupContext ctx, OutputStream out) throws Exception {
            out.write("orders".getBytes());
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) throws Exception {
            in.readAllBytes();
            if (refuse) {
                throw new IllegalStateException("the payload is unreadable");
            }
        }
    }
}
