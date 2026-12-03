package io.github.mohamedsalah13.backupmanager.db.file;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.RetentionRule;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Backs up and restores real SQLite and H2 databases holding real rows. */
class FileDatabaseBackupTest {

    @TempDir
    Path temp;

    private BackupManager manager;

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    // ------------------------------------------------------------------ SQLite

    private Path createSqliteDatabase(int rows) throws SQLException {
        Path file = temp.resolve("app.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customers (id INTEGER PRIMARY KEY, name TEXT, note BLOB)");
            for (int i = 1; i <= rows; i++) {
                statement.execute("INSERT INTO customers (id, name, note) VALUES ("
                        + i + ", 'Customer " + i + "', X'DEADBEEF')");
            }
        }
        return file;
    }

    private long countSqliteRows(Path file) throws SQLException {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + file);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM customers")) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    @Test
    void backsUpAndRestoresSqlite() throws Exception {
        Path database = createSqliteDatabase(250);
        Path restoreTarget = temp.resolve("restored.db");

        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder("sqlite")
                        .source(new SqliteBackupSource(database).restoreTo(restoreTarget))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .build())
                .build();

        BackupRecord record = manager.backupNow("sqlite");
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);

        manager.restore(record.getId());

        assertThat(countSqliteRows(restoreTarget)).isEqualTo(250);
    }

    @Test
    void sqliteSnapshotIsConsistentWhileTheDatabaseIsOpen() throws Exception {
        Path database = createSqliteDatabase(100);

        // Hold an open connection with uncommitted work, as a running application would.
        try (Connection held = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            held.setAutoCommit(false);
            try (Statement statement = held.createStatement()) {
                statement.execute("INSERT INTO customers (id, name) VALUES (9999, 'uncommitted')");
            }

            Path restoreTarget = temp.resolve("restored-open.db");
            manager = BackupManager.builder()
                    .storageRoot(temp.resolve("mgr2"))
                    .job(BackupJob.builder("sqlite")
                            .source(new SqliteBackupSource(database).restoreTo(restoreTarget))
                            .destination(new LocalStorageProvider("disk", temp.resolve("backups2")))
                            .build())
                    .build();

            BackupRecord record = manager.backupNow("sqlite");
            assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
            manager.restore(record.getId());

            // The uncommitted row must not appear in the snapshot.
            assertThat(countSqliteRows(restoreTarget)).isEqualTo(100);
            held.rollback();
        }
    }

    @Test
    void encryptedSqliteBackupRoundTrips() throws Exception {
        Path database = createSqliteDatabase(50);
        Path restoreTarget = temp.resolve("restored-enc.db");

        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr3"))
                .job(BackupJob.builder("sqlite")
                        .source(new SqliteBackupSource(database).restoreTo(restoreTarget))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups3")))
                        .encryptWithPassword("db-passphrase")
                        .build())
                .build();

        BackupRecord record = manager.backupNow("sqlite");
        manager.restore(record.getId());

        assertThat(record.isEncrypted()).isTrue();
        assertThat(countSqliteRows(restoreTarget)).isEqualTo(50);
    }

    @Test
    void keepsTheOriginalWhenTheRestorePayloadIsNotADatabase() throws Exception {
        Path database = createSqliteDatabase(30);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr4"))
                .job(BackupJob.builder("sqlite")
                        .source(new SqliteBackupSource(database))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups4")))
                        .verifyAfterStore(false)
                        .noCompression()
                        .build())
                .build();

        BackupRecord record = manager.backupNow("sqlite");

        // Replace the stored artifact with junk, then clear the checksum so the engine's
        // own guard does not fire first and the source's integrity check is what runs.
        Path artifact = Path.of(record.availableLocations().get(0).getPath());
        Files.writeString(artifact, "this is not a database");

        assertThatThrownBy(() -> manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setVerifyChecksum(false), null))
                .hasMessageContaining("integrity check");

        // The live database is untouched.
        assertThat(countSqliteRows(database)).isEqualTo(30);
    }

    @Test
    void rejectsAMissingSqliteFile() {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr5"))
                .job(BackupJob.builder("sqlite")
                        .source(new SqliteBackupSource(temp.resolve("nope.db")))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups5")))
                        .maxRetries(0)
                        .build())
                .build();

        BackupRecord record = manager.backupNow("sqlite");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("not found");
    }

    @Test
    void retentionRemovesOldSqliteBackups() throws Exception {
        Path database = createSqliteDatabase(10);
        Path backups = temp.resolve("backups6");

        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr6"))
                .job(BackupJob.builder("sqlite")
                        .source(new SqliteBackupSource(database))
                        .destination(new LocalStorageProvider("disk", backups))
                        .retention(RetentionRule.keepLast(2).setMinimumKept(0))
                        .build())
                .build();

        for (int i = 0; i < 3; i++) {
            manager.backupNow("sqlite");
            Thread.sleep(1100);
        }

        assertThat(manager.history("sqlite")).hasSize(2);
        // Two artifacts, each with its manifest beside it.
        try (var files = Files.list(backups.resolve("sqlite"))) {
            assertThat(files).hasSize(4);
        }
    }

    // ---------------------------------------------------------------------- H2

    private String createH2Database(int rows) throws SQLException {
        String url = "jdbc:h2:file:" + temp.resolve("h2db").toAbsolutePath();
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE orders (id INT PRIMARY KEY, total DECIMAL(10,2), label VARCHAR(255))");
            for (int i = 1; i <= rows; i++) {
                statement.execute("INSERT INTO orders VALUES (" + i + ", " + (i * 1.5)
                        + ", 'Order ''" + i + "'' with a quote')");
            }
        }
        return url;
    }

    private long countH2Rows(String url) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM orders")) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    @Test
    void backsUpAndRestoresH2() throws Exception {
        String url = createH2Database(120);

        manager = BackupManager.builder()
                .storageRoot(temp.resolve("h2mgr"))
                .job(BackupJob.builder("h2")
                        .source(new H2BackupSource(url, "sa", ""))
                        .destination(new LocalStorageProvider("disk", temp.resolve("h2backups")))
                        .build())
                .build();

        BackupRecord record = manager.backupNow("h2");
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);

        // Drop everything, then restore over the empty database.
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
        }

        manager.restore(record.getId());

        assertThat(countH2Rows(url)).isEqualTo(120);
    }

    @Test
    void h2BackupPreservesQuotedStrings() throws Exception {
        String url = createH2Database(5);

        manager = BackupManager.builder()
                .storageRoot(temp.resolve("h2mgr2"))
                .job(BackupJob.builder("h2")
                        .source(new H2BackupSource(url, "sa", ""))
                        .destination(new LocalStorageProvider("disk", temp.resolve("h2backups2")))
                        .build())
                .build();

        BackupRecord record = manager.backupNow("h2");
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
        }
        manager.restore(record.getId());

        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT label FROM orders WHERE id = 3")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("Order '3' with a quote");
        }
    }

    @Test
    void h2NativeZipRestoreExplainsWhyItCannotRunOnline() throws Exception {
        String url = createH2Database(10);

        manager = BackupManager.builder()
                .storageRoot(temp.resolve("h2mgr3"))
                .job(BackupJob.builder("h2")
                        .source(new H2BackupSource(url, "sa", "", H2BackupSource.Format.NATIVE_ZIP))
                        .destination(new LocalStorageProvider("disk", temp.resolve("h2backups3")))
                        .build())
                .build();

        BackupRecord record = manager.backupNow("h2");
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);

        assertThatThrownBy(() -> manager.restore(record.getId()))
                .hasMessageContaining("SQL_SCRIPT");
    }

    @Test
    void anH2NativeZipBackupPassesARestoreTestByReadingTheArchiveThrough() throws Exception {
        String url = createH2Database(10);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("h2mgr-zip"))
                .job(BackupJob.builder("h2")
                        .source(new H2BackupSource(url, "sa", "", H2BackupSource.Format.NATIVE_ZIP))
                        .destination(new LocalStorageProvider("disk", temp.resolve("h2backups-zip")))
                        .restoreTest(Schedule.manual(), RestoreTest.Method.SCRATCH)
                        .build())
                .build();
        manager.backupNow("h2");

        // It cannot be restored online, but a test must not fail it for that.
        RestoreTest result = manager.testLatestRestore("h2", null).orElseThrow();

        assertThat(result.passed()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.method()).isEqualTo(RestoreTest.Method.READ);
        assertThat(countH2Rows(url)).isEqualTo(10);
    }

    @Test
    void anH2RestoreTestRunsTheScriptIntoAScratchDatabaseAndLeavesTheLiveOneAlone() throws Exception {
        String url = createH2Database(50);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("h2mgr4"))
                .job(BackupJob.builder("h2")
                        .source(new H2BackupSource(url, "sa", ""))
                        .destination(new LocalStorageProvider("disk", temp.resolve("h2backups4")))
                        .restoreTest(Schedule.manual(), RestoreTest.Method.SCRATCH)
                        .build())
                .build();
        manager.backupNow("h2");
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO orders VALUES (51, 1.0, 'after the backup')");
        }
        List<String> steps = new CopyOnWriteArrayList<>();
        ProgressCallback progress = p -> {
            if (p.message() != null && p.message().step() == ProgressStep.RESTORING_TO_SCRATCH) {
                steps.add(p.detail());
            }
        };

        RestoreTest result = manager.testLatestRestore("h2", progress).orElseThrow();

        assertThat(result.passed()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.method()).isEqualTo(RestoreTest.Method.SCRATCH);
        assertThat(steps).singleElement().asString().contains("jdbc:h2:mem:bm_restore_test_");
        assertThat(countH2Rows(url)).as("the live database was not restored over").isEqualTo(51);
    }

    @Test
    void anH2BackupRestoresIntoAnotherDatabaseByItsUrlAndRefusesAnythingElse() throws Exception {
        String url = createH2Database(20);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("h2mgr5"))
                .job(BackupJob.builder("h2")
                        .source(new H2BackupSource(url, "sa", ""))
                        .destination(new LocalStorageProvider("disk", temp.resolve("h2backups5")))
                        .build())
                .build();
        BackupRecord record = manager.backupNow("h2");
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM orders WHERE id > 10");
        }
        String copy = "jdbc:h2:file:" + temp.resolve("h2copy").toAbsolutePath();

        manager.restore(record.getId(), new RestoreEngine.RestoreOptions().setTargetOverride(copy), null);

        assertThat(countH2Rows(copy)).isEqualTo(20);
        assertThat(countH2Rows(url)).as("the live database is left as it was").isEqualTo(10);

        // Once ignored, so the backup went over the live database instead.
        assertThatThrownBy(() -> manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setTargetOverride(temp.resolve("elsewhere").toString()), null))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("JDBC URL");
        assertThat(countH2Rows(url)).isEqualTo(10);
    }

    @Test
    void aSqliteScratchTestReadsTheBackupThroughAndSaysSo() throws Exception {
        Path database = createSqliteDatabase(30);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("sqlitemgr-test"))
                .job(BackupJob.builder("sqlite")
                        .source(new SqliteBackupSource(database))
                        .destination(new LocalStorageProvider("disk", temp.resolve("sqlite-test-backups")))
                        .restoreTest(Schedule.manual(), RestoreTest.Method.SCRATCH)
                        .build())
                .build();
        manager.backupNow("sqlite");

        RestoreTest result = manager.testLatestRestore("sqlite", null).orElseThrow();

        assertThat(result.passed()).isTrue();
        assertThat(result.method()).isEqualTo(RestoreTest.Method.READ);
        assertThat(countSqliteRows(database)).isEqualTo(30);
    }
}
