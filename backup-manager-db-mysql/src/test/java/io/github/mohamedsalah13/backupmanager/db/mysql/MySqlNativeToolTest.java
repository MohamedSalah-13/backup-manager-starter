package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import io.github.mohamedsalah13.backupmanager.core.util.ProcessRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The {@code mysqldump} and {@code mysql} client path against a real server, with the real
 * tools. Skipped when the tools are not installed; name them with
 * {@code -Dbackup.test.mysqldump=...} and {@code -Dbackup.test.mysqlclient=...} when they are
 * not on {@code PATH}.
 */
class MySqlNativeToolTest {

    private static final String JOB = "sales";
    private static final String ARABIC = "شركة النور للتجارة";

    @TempDir
    Path temp;

    private MySqlTestServer.Server server;
    private String database;
    private String restored;
    private String mysqldump;
    private String mysqlClient;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws SQLException {
        mysqldump = System.getProperty("backup.test.mysqldump", "mysqldump");
        mysqlClient = System.getProperty("backup.test.mysqlclient", "mysql");
        Assumptions.assumeTrue(ProcessRunner.isAvailable(mysqldump, "--version")
                        && ProcessRunner.isAvailable(mysqlClient, "--version"),
                "mysqldump and the mysql client are not installed");

        server = findServer();
        database = server.createDatabase();
        restored = server.createDatabase();
        try (Connection connection = server.connect(database);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customers ("
                    + " id INT PRIMARY KEY,"
                    + " name VARCHAR(100) NOT NULL,"
                    + " logo BLOB) ENGINE=InnoDB");
            statement.execute("INSERT INTO customers VALUES (1, '" + ARABIC + "', X'00FF10DEADBEEF')");
            statement.execute("INSERT INTO customers VALUES (2, 'O''Brien; -- not a comment', NULL)");
            statement.execute("CREATE VIEW customer_names AS SELECT id, name FROM customers");
        }
    }

    /** The server these tests run against; a subclass runs the same tests against another. */
    MySqlTestServer.Server findServer() {
        return MySqlTestServer.require();
    }

    @AfterEach
    void tearDown() throws SQLException {
        if (manager != null) {
            manager.close();
        }
        if (server != null) {
            server.dropDatabase(database);
            server.dropDatabase(restored);
        }
    }

    @Test
    void backsUpAndRestoresThroughTheNativeTools() throws Exception {
        BackupRecord record = backUp(MySqlBackupSource.Strategy.NATIVE_TOOL);

        assertThat(record.getAttributes()).containsEntry("dumpStrategy", "mysqldump");

        manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setTargetOverride(restored), ProgressCallback.NOOP);

        try (Connection connection = server.connect(restored);
             Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("SELECT name, HEX(logo) FROM customers WHERE id = 1")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo(ARABIC);
                assertThat(rs.getString(2)).isEqualTo("00FF10DEADBEEF");
            }
            try (ResultSet rs = statement.executeQuery("SELECT name FROM customer_names WHERE id = 2")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("O'Brien; -- not a comment");
            }
        }
    }

    @Test
    void aPasswordThatAnOptionsFileWouldMisreadStillReachesTheTools() throws Exception {
        // Unquoted, everything from the '#' on was a comment, and the tools logged in with "p".
        String user = "bm_q" + Long.toHexString(System.nanoTime() & 0xFFFFFFL);
        String password = "p#ss \"quoted\" \\back w'rd";
        try (Connection admin = server.connect("");
             Statement statement = admin.createStatement()) {
            statement.execute("CREATE USER '" + user + "'@'%' IDENTIFIED BY " + SqlValueWriter.quote(password));
            statement.execute("GRANT ALL PRIVILEGES ON *.* TO '" + user + "'@'%'");
        }
        try {
            BackupRecord record = backUp(MySqlBackupSource.Strategy.NATIVE_TOOL,
                    MySqlConfig.of(server.host(), server.port(), database, user, password));
            manager.restore(record.getId(),
                    new RestoreEngine.RestoreOptions().setTargetOverride(restored), ProgressCallback.NOOP);

            try (Connection connection = server.connect(restored);
                 Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM customers")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(2);
            }
        } finally {
            try (Connection admin = server.connect("");
                 Statement statement = admin.createStatement()) {
                statement.execute("DROP USER IF EXISTS '" + user + "'@'%'");
            }
        }
    }

    private BackupRecord backUp(MySqlBackupSource.Strategy strategy) {
        return backUp(strategy, server.config(database));
    }

    private BackupRecord backUp(MySqlBackupSource.Strategy strategy, MySqlConfig connection) {
        MySqlConfig config = connection
                .setMysqldumpPath(mysqldump)
                .setMysqlClientPath(mysqlClient);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder(JOB)
                        .source(new MySqlBackupSource(config, strategy))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .maxRetries(0)
                        .build())
                .build();
        BackupRecord record = manager.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        return record;
    }
}
