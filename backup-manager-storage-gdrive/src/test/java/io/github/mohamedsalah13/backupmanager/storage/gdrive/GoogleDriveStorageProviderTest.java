package io.github.mohamedsalah13.backupmanager.storage.gdrive;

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

/** The Google Drive provider through the real client library, against {@link FakeDrive}. */
class GoogleDriveStorageProviderTest {

    @TempDir
    Path temp;

    private final FakeDrive drive = new FakeDrive();

    @Test
    void storesFetchesListsAndDeletesAnArtifact() throws Exception {
        GoogleDriveStorageProvider provider = provider(UnaryOperator.identity());
        provider.init();
        Path artifact = randomFile("shop-1.sql.gz", 300 * 1024);

        String id = provider.store(artifact, "shop/2026/shop-1.sql.gz", ProgressCallback.NOOP);

        // The id is what is returned and recorded; the name path finds the same file.
        FakeDrive.Node stored = drive.file(id);
        assertThat(stored.name).isEqualTo("shop-1.sql.gz");
        assertThat(stored.content).isEqualTo(Files.readAllBytes(artifact));
        assertThat(provider.exists(id)).isTrue();
        assertThat(provider.exists("shop/2026/shop-1.sql.gz")).isTrue();
        Path fetched = temp.resolve("fetched/shop.sql.gz");
        provider.fetch(id, fetched, ProgressCallback.NOOP);
        assertThat(fetched).hasSameBinaryContentAs(artifact);

        RemoteEntry listed = provider.list("shop/2026").get(0);
        assertThat(listed.path()).isEqualTo("shop/2026/shop-1.sql.gz");
        assertThat(listed.size()).isEqualTo(Files.size(artifact));
        assertThat(listed.lastModified()).isNotNull();
        Path fetchedByName = temp.resolve("by-name");
        provider.fetch(listed.path(), fetchedByName, ProgressCallback.NOOP);
        assertThat(fetchedByName).hasSameBinaryContentAs(artifact);

        provider.delete(id);
        assertThat(provider.exists(id)).isFalse();
        assertThat(provider.exists("shop/2026/shop-1.sql.gz")).isFalse();
        // Retention may delete a copy someone already removed by hand.
        provider.delete(id);
    }

    @Test
    void storingThePathAgainReplacesTheFileInsteadOfAddingASecond() throws Exception {
        GoogleDriveStorageProvider provider = provider(UnaryOperator.identity());
        String first = provider.store(randomFile("a", 100), "shop/shop-1.sql.gz", ProgressCallback.NOOP);
        Path newer = randomFile("b", 200);

        String second = provider.store(newer, "shop/shop-1.sql.gz", ProgressCallback.NOOP);

        assertThat(second).isEqualTo(first);
        String shop = drive.children(FakeDrive.ROOT, "shop").get(0).id;
        assertThat(drive.children(shop, "shop-1.sql.gz")).singleElement()
                .satisfies(node -> assertThat(node.content).isEqualTo(Files.readAllBytes(newer)));
    }

    @Test
    void eachFolderIsCreatedOnceEvenAcrossRestarts() throws Exception {
        provider(UnaryOperator.identity()).store(randomFile("a", 10), "shop/2026/a.sql.gz", ProgressCallback.NOOP);
        provider(UnaryOperator.identity()).store(randomFile("b", 10), "shop/2026/b.sql.gz", ProgressCallback.NOOP);

        assertThat(drive.children(FakeDrive.ROOT, "shop")).hasSize(1);
        String shop = drive.children(FakeDrive.ROOT, "shop").get(0).id;
        assertThat(drive.children(shop, "2026")).hasSize(1);
    }

    @Test
    void namesWithQuotesSurviveTheSearchQueries() throws Exception {
        // Drive's queries are single-quoted; an unescaped quote is a syntax error there. A backslash
        // never reaches a name: the provider reads it as a folder separator, as on Windows.
        GoogleDriveStorageProvider provider = provider(UnaryOperator.identity());
        Path artifact = randomFile("x", 64);
        String path = "O'Brien & Sons/it's \"final\".sql.gz";

        String id = provider.store(artifact, path, ProgressCallback.NOOP);

        assertThat(provider.list("O'Brien & Sons")).extracting(RemoteEntry::path).containsExactly(path);
        assertThat(provider.exists(path)).isTrue();
        assertThat(drive.file(id).name).isEqualTo("it's \"final\".sql.gz");
    }

    @Test
    void aLongFolderIsReadPageByPage() throws Exception {
        drive.pageLimit = 2;
        String shop = drive.folder(FakeDrive.ROOT, "shop").id;
        for (int i = 0; i < 5; i++) {
            drive.put(shop, "shop-" + i + ".sql.gz", new byte[]{(byte) i});
        }

        assertThat(provider(UnaryOperator.identity()).list("shop")).extracting(RemoteEntry::fileName)
                .containsExactlyInAnyOrder("shop-0.sql.gz", "shop-1.sql.gz", "shop-2.sql.gz",
                        "shop-3.sql.gz", "shop-4.sql.gz");
    }

    @Test
    void aFolderNoBackupHasReachedYetListsAsEmpty() throws Exception {
        assertThat(provider(UnaryOperator.identity()).list("shop")).isEmpty();
    }

    @Test
    void aMissingArtifactIsReportedAsMissing() throws Exception {
        GoogleDriveStorageProvider provider = provider(UnaryOperator.identity());

        assertThat(provider.exists("1NoSuchId")).isFalse();
        assertThat(provider.exists("shop/nowhere.sql.gz")).isFalse();
        assertThatThrownBy(() -> provider.fetch("shop/nowhere.sql.gz", temp.resolve("x"), ProgressCallback.NOOP))
                .isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void aBackupFolderThatCannotBeOpenedIsReportedWhenTheProviderStarts() {
        GoogleDriveStorageProvider provider = provider(b -> b.rootFolderId("1NotSharedWithUs"));

        assertThatThrownBy(provider::init)
                .isInstanceOf(BackupException.Storage.class)
                .hasMessageContaining("1NotSharedWithUs");
        assertThat(provider.isHealthy()).isFalse();
    }

    @Test
    void artifactsGoUnderTheConfiguredFolder() throws Exception {
        String backups = drive.folder(FakeDrive.ROOT, "Backups").id;
        GoogleDriveStorageProvider provider = provider(b -> b.rootFolderId(backups));

        String id = provider.store(randomFile("a", 10), "shop/a.sql.gz", ProgressCallback.NOOP);

        String shop = drive.children(backups, "shop").get(0).id;
        assertThat(drive.file(id).parent).isEqualTo(shop);
        assertThat(drive.children(FakeDrive.ROOT, "shop")).isEmpty();
    }

    @Test
    void theFreeSpaceIsWhatTheQuotaLeavesAndUnknownWithoutOne() {
        drive.quotaLimit = 1000L;
        drive.quotaUsage = 300L;
        assertThat(provider(UnaryOperator.identity()).availableSpace()).isEqualTo(700);

        drive.quotaLimit = null;
        assertThat(provider(UnaryOperator.identity()).availableSpace()).isEqualTo(-1);
    }

    @Test
    void anUploadDriveTurnsAwayIsRetriedByTheJob() throws Exception {
        drive.failNext("POST /upload/drive/v3/files", 503, 500);
        Path data = dataFolder();

        try (BackupManager manager = manager(temp.resolve("machine"), data, data, 2)) {
            BackupRecord record = manager.backupNow("erp", BackupType.FULL, ProgressCallback.NOOP);

            assertThat(record.getStatus()).as(String.valueOf(record.getErrorMessage())).isEqualTo(BackupStatus.SUCCESS);
            assertThat(drive.file(record.getLocations().get(0).getPath()).content).isNotEmpty();
        }
    }

    @Test
    void aCatalogLostWithTheMachineIsRebuiltFromDriveAndRestores() throws Exception {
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

    private GoogleDriveStorageProvider provider(UnaryOperator<GoogleDriveStorageProvider.Builder> settings) {
        return settings.apply(GoogleDriveStorageProvider.builder().drive(drive.drive())).build();
    }

    private Path randomFile(String name, int size) throws IOException {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return Files.write(temp.resolve(name), bytes);
    }
}
