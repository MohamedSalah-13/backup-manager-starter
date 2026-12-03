package io.github.mohamedsalah13.backupmanager.storage.dropbox;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider.RemoteEntry;
import io.github.mohamedsalah13.backupmanager.core.catalog.CatalogRebuilder;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Random;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The Dropbox provider through the real SDK, against {@link FakeDropbox}. */
class DropboxStorageProviderTest {

    @TempDir
    Path temp;

    private final FakeDropbox dropbox = new FakeDropbox();

    @Test
    void storesFetchesListsAndDeletesAnArtifact() throws Exception {
        DropboxStorageProvider provider = provider(UnaryOperator.identity());
        provider.init();
        Path artifact = randomFile("Shop-1.sql.gz", 300 * 1024);

        String stored = provider.store(artifact, "Shop/Shop-1.sql.gz", ProgressCallback.NOOP);

        // Dropbox answers with the lower-cased path, and finds the file under any case.
        assertThat(stored).isEqualTo("/backups/shop/shop-1.sql.gz");
        assertThat(dropbox.content("/Backups/Shop/Shop-1.sql.gz")).isEqualTo(Files.readAllBytes(artifact));
        assertThat(provider.exists(stored)).isTrue();
        Path fetched = temp.resolve("fetched/shop.sql.gz");
        provider.fetch(stored, fetched, ProgressCallback.NOOP);
        assertThat(fetched).hasSameBinaryContentAs(artifact);

        assertThat(provider.list("Shop")).singleElement().satisfies(entry -> {
            assertThat(entry.path()).isEqualTo(stored);
            assertThat(entry.size()).isEqualTo(Files.size(artifact));
            assertThat(entry.lastModified()).isNotNull();
        });

        provider.delete(stored);
        assertThat(provider.exists(stored)).isFalse();
    }

    @Test
    void deletingWhatIsAlreadyGoneIsNotAnError() throws Exception {
        // Someone tidied the folder by hand. Retention must still be able to forget that backup.
        DropboxStorageProvider provider = provider(UnaryOperator.identity());

        provider.delete("/backups/shop/removed-by-hand.sql.gz");
    }

    @Test
    void aMissingArtifactIsReportedAsMissing() throws Exception {
        DropboxStorageProvider provider = provider(UnaryOperator.identity());

        assertThat(provider.exists("nowhere.sql.gz")).isFalse();
        assertThatThrownBy(() -> provider.fetch("nowhere.sql.gz", temp.resolve("x"), ProgressCallback.NOOP))
                .isInstanceOf(FileNotFoundException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {FakeDropbox.FOUR_MB, 2 * FakeDropbox.FOUR_MB, 2 * FakeDropbox.FOUR_MB + 5})
    void aLargeArtifactGoesUpThroughAnUploadSession(int size) throws Exception {
        DropboxStorageProvider provider = provider(b -> b.simpleUploadLimit(1024).chunkSize(FakeDropbox.FOUR_MB));
        Path artifact = randomFile("big.sql.gz", size);

        String stored = provider.store(artifact, "big.sql.gz", ProgressCallback.NOOP);

        assertThat(dropbox.calls).contains("files/upload_session/start", "files/upload_session/finish")
                .doesNotContain("files/upload");
        assertThat(dropbox.content(stored)).isEqualTo(Files.readAllBytes(artifact));
    }

    @Test
    void aLongFolderIsReadPageByPage() throws Exception {
        dropbox.pageSize = 2;
        for (int i = 0; i < 5; i++) {
            dropbox.put("/backups/shop/shop-" + i + ".sql.gz", new byte[]{(byte) i});
        }

        assertThat(provider(UnaryOperator.identity()).list("shop")).extracting(RemoteEntry::fileName)
                .containsExactlyInAnyOrder("shop-0.sql.gz", "shop-1.sql.gz", "shop-2.sql.gz",
                        "shop-3.sql.gz", "shop-4.sql.gz");
        assertThat(dropbox.calls).contains("files/list_folder/continue");
    }

    @Test
    void aFolderNoBackupHasReachedYetListsAsEmpty() throws Exception {
        assertThat(provider(UnaryOperator.identity()).list("shop")).isEmpty();
    }

    @Test
    void pathsStayUnderTheRootFolderWhateverTheSlashes() throws Exception {
        Path artifact = randomFile("a.sql.gz", 10);

        assertThat(provider(b -> b.rootPath("nightly\\")).store(artifact, "shop\\a.sql.gz", ProgressCallback.NOOP))
                .isEqualTo("/nightly/shop/a.sql.gz");
        assertThat(provider(b -> b.rootPath("/")).store(artifact, "a.sql.gz", ProgressCallback.NOOP))
                .isEqualTo("/a.sql.gz");
    }

    @Test
    void aRevokedTokenIsReportedWhenTheProviderStarts() {
        dropbox.acceptedToken = "a-newer-token";

        assertThatThrownBy(() -> provider(UnaryOperator.identity()).init())
                .isInstanceOf(BackupException.Storage.class)
                .hasMessageContaining("Could not authenticate with Dropbox");
        assertThat(provider(UnaryOperator.identity()).isHealthy()).isFalse();
    }

    @Test
    void theFreeSpaceIsWhatTheAccountHasLeft() {
        dropbox.used = 300;
        dropbox.allocated = 1000;

        assertThat(provider(UnaryOperator.identity()).availableSpace()).isEqualTo(700);
    }

    @Test
    void anUploadDropboxTurnsAwayIsRetriedByTheJob() throws Exception {
        // A rate limit, then a server error: both pass, and the job's retry gets the copy up.
        dropbox.failNext("files/upload", 429, 500);
        Path data = dataFolder();

        try (BackupManager manager = manager(temp.resolve("machine"), data, data, 2)) {
            BackupRecord record = manager.backupNow("erp", BackupType.FULL, ProgressCallback.NOOP);

            assertThat(record.getStatus()).as(String.valueOf(record.getErrorMessage())).isEqualTo(BackupStatus.SUCCESS);
            // Three tries for the artifact, then one for the manifest beside it.
            assertThat(dropbox.calls.stream().filter("files/upload"::equals)).hasSize(4);
            assertThat(dropbox.content(record.getLocations().get(0).getPath())).isNotNull();
        }
    }

    @Test
    void aCatalogLostWithTheMachineIsRebuiltFromDropboxAndRestores() throws Exception {
        Path data = dataFolder();
        BackupRecord original;
        try (BackupManager first = manager(temp.resolve("machine-1"), data, data, 0)) {
            original = first.backupNow("erp", BackupType.FULL, ProgressCallback.NOOP);
            assertThat(original.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        }

        Path restored = temp.resolve("restored");
        try (BackupManager second = manager(temp.resolve("machine-2"), data, restored, 0)) {
            CatalogRebuilder.Result result = second.importFromDestinations("erp");

            assertThat(result.problems()).isEmpty();
            assertThat(result.imported()).isEqualTo(1);
            assertThat(second.history("erp").get(0).getId()).isEqualTo(original.getId());
            second.restore(original.getId(), new RestoreEngine.RestoreOptions(), ProgressCallback.NOOP);
        }
        assertThat(restored.resolve("data/invoices.csv")).hasContent("1,شركة النور,100.00\n");
    }

    private Path dataFolder() throws IOException {
        Path data = Files.createDirectories(temp.resolve("data"));
        Files.writeString(data.resolve("invoices.csv"), "1,شركة النور,100.00\n", StandardCharsets.UTF_8);
        return data;
    }

    private BackupManager manager(Path machine, Path data, Path restoreTo, int retries) {
        return BackupManager.builder()
                .storageRoot(machine)
                .job(BackupJob.builder("erp")
                        .source(new FileSystemBackupSource(data).restoreTo(restoreTo))
                        .destination(provider(UnaryOperator.identity()))
                        .maxRetries(retries)
                        .retryDelay(Duration.ofMillis(10))
                        .build())
                .build();
    }

    private DropboxStorageProvider provider(UnaryOperator<DropboxStorageProvider.Builder> settings) {
        return settings.apply(DropboxStorageProvider.builder().client(dropbox.client())).build();
    }

    private Path randomFile(String name, int size) throws IOException {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return Files.write(temp.resolve(name), bytes);
    }
}
