package io.github.mohamedsalah13.backupmanager.spring.actuate;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(60)
class BackupEndpointTest {

    @TempDir
    Path temp;

    private final CountDownLatch dumping = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private BackupManager manager;

    @AfterEach
    void tearDown() {
        release.countDown();
        if (manager != null) {
            manager.close();
        }
    }

    @Test
    void reportsARefusedRunInsteadOfClaimingItStarted() throws Exception {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder("orders")
                        .source(new HeldSource())
                        .destination(new LocalStorageProvider("disk", temp.resolve("disk")))
                        .build())
                .build();
        BackupEndpoint endpoint = new BackupEndpoint(manager);

        assertThat(endpoint.runJob("orders")).containsEntry("started", true);
        assertThat(dumping.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(endpoint.runJob("orders"))
                .containsEntry("started", false)
                .hasEntrySatisfying("reason", reason -> assertThat((String) reason).contains("busy"));
        assertThat(endpoint.runJob("no-such-job")).containsEntry("started", false);
    }

    /** Stays inside its dump until the test lets it go. */
    private final class HeldSource implements BackupSource {

        @Override
        public String type() {
            return "held";
        }

        @Override
        public void dump(BackupContext ctx, OutputStream out) throws Exception {
            dumping.countDown();
            release.await();
            out.write(1);
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) {
        }
    }
}
