package io.github.mohamedsalah13.backupmanager.examples.desktop;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.RetentionRule;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings.Destination;
import io.github.mohamedsalah13.backupmanager.core.settings.InMemorySecretStore;
import io.github.mohamedsalah13.backupmanager.core.settings.SecretStore;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import io.github.mohamedsalah13.backupmanager.db.file.SqliteBackupSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * The whole backup configuration for the desktop example, deliberately separate from the
 * JavaFX code.
 *
 * <p>Keeping it out of the {@code Application} class is worth copying: backup settings are
 * exactly the kind of thing you want to unit test, and anything living inside
 * {@code Application.init()} can only be exercised by starting a real window.
 *
 * <p>The database job is split in two. What a user may change, where the copies go, the
 * password, how many are kept and when it runs, is a {@link BackupSettings} that the Settings
 * tab edits; what the application decides, the source and the backup at closing, is code.
 */
public final class DemoBackupSetup {

    public static final String DATABASE_JOB = "customers-db";

    /** The password of the first run. A real application asks for one, on its Settings tab. */
    static final String DEMO_PASSWORD = "demo-passphrase-change-me";

    private DemoBackupSetup() {
    }

    /**
     * @param root      folder everything lives under; delete it to reset the example
     * @param database  the SQLite file to protect
     * @param documents the folder to protect
     * @param password  encryption passphrase, or {@code null} to store artifacts unencrypted
     */
    public static BackupManager createManager(Path root, Path database, Path documents,
                                              String password) {
        SecretStore secrets = new InMemorySecretStore();
        BackupSettings settings = defaultSettings(root);
        try {
            if (password != null && !password.isBlank()) {
                settings.changePassword(secrets, password.toCharArray());
            } else {
                settings = settings.withEncrypted(false);
            }
            return createManager(root, database, documents, settings, secrets);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The two jobs, the database one made from {@code settings}. */
    public static BackupManager createManager(Path root, Path database, Path documents,
                                              BackupSettings settings, SecretStore secrets) throws IOException {
        BackupJob documentsJob = BackupJob.builder("documents")
                .description("User documents folder")
                .source(new FileSystemBackupSource(documents)
                        .exclude("**/*.tmp")
                        // Restoring into a separate folder means a mis-click cannot
                        // destroy the live documents.
                        .restoreTo(root.resolve("restored-documents")))
                .destination(new LocalStorageProvider("local", root.resolve("backups")))
                .schedule(Schedule.every(Duration.ofHours(6)))
                .retention(RetentionRule.keepLast(10))
                .build();

        return BackupManager.builder()
                // Catalog and staging live here. The staging area needs room for the
                // largest artifact any job will produce.
                .storageRoot(root.resolve("backup-state"))
                .job(databaseJob(database, settings, secrets))
                .job(documentsJob)
                .build();
    }

    /**
     * The database job: its source and its backup at closing from here, the rest from
     * {@code settings}. Called again with what the Settings tab saved, and registered in place
     * of the old one.
     */
    public static BackupJob databaseJob(Path database, BackupSettings settings, SecretStore secrets)
            throws IOException {
        BackupJob.Builder job = BackupJob.builder(DATABASE_JOB)
                .description("The application's SQLite database")
                .source(new SqliteBackupSource(database))
                // One last backup as the window closes, which closing waits for at most 30
                // seconds. DesktopExampleApp asks for it with manager.backupOnShutdown().
                .backupOnShutdown(Duration.ofSeconds(30))
                .verifyAfterStore(true);
        return settings.applyTo(job, secrets).build();
    }

    /** What the Settings tab shows the first time. */
    public static BackupSettings defaultSettings(Path root) {
        return BackupSettings.create()
                .withDestinations(List.of(
                        Destination.local("local", root.resolve("backups")),
                        // A second copy on separate media. In a deployed application this
                        // would be a UNC share or a removable drive, \\nas\backups.
                        Destination.local("copy", root.resolve("backups-copy"))))
                .withEncrypted(true)
                // A desktop application is rarely open at 02:30. If it was closed then, the
                // backup runs a minute after it next starts instead of being skipped.
                .withSchedule(Schedule.dailyAt(2, 30).catchUpIfMissed(true))
                .withRetention(RetentionRule.gfs(7, 4, 6, 0).setMinimumKept(2));
    }

    /**
     * The settings the Settings tab saved in {@code file}, or, the first time, the defaults,
     * written there with the demo's password put in {@code secrets}. The file holds no secret.
     */
    public static BackupSettings loadSettings(Path root, Path file, SecretStore secrets) throws IOException {
        if (Files.exists(file)) {
            return BackupSettings.read(file);
        }
        BackupSettings settings = defaultSettings(root);
        settings.changePassword(secrets, DEMO_PASSWORD.toCharArray());
        settings.write(file);
        return settings;
    }
}
