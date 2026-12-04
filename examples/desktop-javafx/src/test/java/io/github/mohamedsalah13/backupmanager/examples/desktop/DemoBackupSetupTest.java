package io.github.mohamedsalah13.backupmanager.examples.desktop;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.FileSecretStore;
import io.github.mohamedsalah13.backupmanager.core.settings.SecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises the desktop example's real configuration without starting a window.
 *
 * <p>This is the reason {@link DemoBackupSetup} is separate from the {@code Application}
 * class: the sample is documentation, and documentation that has never been run is a guess.
 */
class DemoBackupSetupTest {

    @TempDir
    Path root;

    private DemoDatabase database;
    private Path documents;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws Exception {
        database = new DemoDatabase(root.resolve("app/customers.db"));
        database.createIfMissing();

        documents = Files.createDirectories(root.resolve("app/documents"));
        Files.writeString(documents.resolve("notes.txt"), "kept");
        Files.writeString(documents.resolve("scratch.tmp"), "excluded");

        manager = DemoBackupSetup.createManager(
                root, database.getFile(), documents, "test-passphrase");
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    @Test
    void configuresBothJobs() {
        assertThat(manager.getJobs()).hasSize(2);
        assertThat(manager.getJob("customers-db")).isPresent();
        assertThat(manager.getJob("documents")).isPresent();
    }

    @Test
    void backsUpTheDatabaseToBothDestinations() {
        BackupRecord record = manager.backupNow("customers-db");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.isEncrypted()).isTrue();
        assertThat(record.availableLocations())
                .extracting(l -> l.getProviderName())
                .containsExactlyInAnyOrder("local", "copy");
    }

    @Test
    void restoresTheDatabaseAfterDataLoss() throws Exception {
        assertThat(database.countRows()).isEqualTo(500);
        BackupRecord record = manager.backupNow("customers-db");
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);

        database.addCustomer("added after the backup");
        assertThat(database.countRows()).isEqualTo(501);

        manager.restore(record.getId());

        assertThat(database.countRows()).isEqualTo(500);
    }

    @Test
    void documentsBackupHonoursTheExclusion() {
        BackupRecord record = manager.backupNow("documents");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        // notes.txt only; the .tmp file is filtered out.
        assertThat(record.getAttributes()).containsEntry("fileCount", "1");
    }

    @Test
    void documentsRestoreGoesToASeparateFolderNotOverTheOriginal() throws IOException {
        BackupRecord record = manager.backupNow("documents");

        manager.restore(record.getId());

        assertThat(root.resolve("restored-documents/documents/notes.txt")).exists();
        // The live folder is untouched, including the file that was never backed up.
        assertThat(documents.resolve("scratch.tmp")).exists();
    }

    @Test
    void everyBackupVerifiesEndToEnd() {
        BackupRecord record = manager.backupNow("customers-db");

        assertThat(manager.testRestore(record.getId(), null)).isTrue();
    }

    @Test
    void schedulesAreAutomatic() {
        manager.start();

        assertThat(manager.nextRunOf("customers-db")).isPresent();
        assertThat(manager.nextRunOf("documents")).isPresent();
    }

    @Test
    void aDatabaseNeverBackedUpIsBackedUpAMinuteAfterStartNotAt0230() {
        manager.start();

        // Booked a minute out by the catch-up; the next 02:30 is hours away at any time of day
        // but the minutes just before it.
        assertThat(manager.nextRunOf("customers-db")).get()
                .satisfies(next -> assertThat(next).isBefore(ZonedDateTime.now().plusMinutes(2)));
    }

    @Test
    void closingBacksUpTheDatabaseAndNothingElse() {
        List<BackupRecord> records = manager.backupOnShutdown();

        assertThat(manager.getJob("customers-db").orElseThrow().getShutdownBackupWait())
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(records).extracting(BackupRecord::getJobName).containsExactly("customers-db");
        assertThat(records).extracting(BackupRecord::getStatus).containsExactly(BackupStatus.SUCCESS);
        assertThat(manager.history("documents")).isEmpty();
    }

    @Test
    void theSettingsTabStartsFromTheDemosJobAndKeepsThePasswordOutOfTheSettingsFile() throws Exception {
        Path file = root.resolve("settings.json");
        SecretStore secrets = new FileSecretStore(root.resolve("secrets.json"));

        BackupSettings first = DemoBackupSetup.loadSettings(root, file, secrets);

        assertThat(first.getDestinations()).extracting(BackupSettings.Destination::name)
                .containsExactly("local", "copy");
        assertThat(first.isEncrypted()).isTrue();
        assertThat(Files.readString(file)).doesNotContain(DemoBackupSetup.DEMO_PASSWORD);
        assertThat(first.hasPassword(secrets)).isTrue();
        assertThat(DemoBackupSetup.loadSettings(root, file, secrets).toJson())
                .as("read back, not made again").isEqualTo(first.toJson());
    }

    @Test
    void savedSettingsReplaceTheDatabaseJobAndItsEncryptedBackupsStillRestore() throws Exception {
        SecretStore secrets = new FileSecretStore(root.resolve("secrets.json"));
        BackupSettings settings = DemoBackupSetup.loadSettings(root, root.resolve("settings.json"), secrets);
        manager.registerJob(DemoBackupSetup.databaseJob(database.getFile(), settings, secrets));
        BackupRecord encrypted = manager.backupNow(DemoBackupSetup.DATABASE_JOB);
        assertThat(encrypted.isEncrypted()).isTrue();

        // What Save on the Settings tab does: no encryption, and a third destination. The two
        // stay, because a backup is fetched from the destination of the name it went to.
        List<BackupSettings.Destination> three = new ArrayList<>(settings.getDestinations());
        three.add(BackupSettings.Destination.local("usb", root.resolve("usb")));
        BackupSettings saved = settings.withEncrypted(false).withDestinations(three);
        manager.registerJob(DemoBackupSetup.databaseJob(database.getFile(), saved, secrets));
        Thread.sleep(1100);
        BackupRecord plain = manager.backupNow(DemoBackupSetup.DATABASE_JOB);

        assertThat(plain.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(plain.isEncrypted()).isFalse();
        assertThat(plain.availableLocations()).extracting(l -> l.getProviderName())
                .containsExactlyInAnyOrder("local", "copy", "usb");

        database.addCustomer("added after both backups");
        manager.restore(encrypted.getId());
        assertThat(database.countRows()).as("the password was kept for the backups made with it")
                .isEqualTo(500);
    }
}
