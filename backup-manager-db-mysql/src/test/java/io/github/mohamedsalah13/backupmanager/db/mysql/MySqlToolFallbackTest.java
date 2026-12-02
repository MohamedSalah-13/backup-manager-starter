package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What happens when {@code mysqldump} is installed but does not work, against a real server and
 * a stand-in for the tool: a script that answers {@code --version} like MariaDB's and then
 * fails the way the real one does on an option or a login it does not accept.
 */
class MySqlToolFallbackTest {

    private static final String JOB = "sales";
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");

    @TempDir
    Path temp;

    private MySqlTestServer.Server server;
    private String database;
    private String restored;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws SQLException {
        server = MySqlTestServer.require();
        database = server.createDatabase();
        restored = server.createDatabase();
        try (Connection connection = server.connect(database);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customers (id INT PRIMARY KEY, name VARCHAR(100)) ENGINE=InnoDB");
            statement.execute("INSERT INTO customers VALUES (1, 'first'), (2, 'second')");
        }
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
    void autoTakesTheDumpOverJdbcWhenTheToolFailsBeforeWritingAnything() throws Exception {
        Path tool = failingTool(false);

        BackupRecord record = backUp(tool, MySqlBackupSource.Strategy.AUTO);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes())
                .containsEntry("dumpStrategy", "jdbc")
                .containsEntry(MySqlBackupSource.ATTR_DUMP_TOOL, "MariaDB 10.11");
        assertThat(record.getAttributes().get(MySqlBackupSource.ATTR_NATIVE_TOOL_ERROR))
                .contains("simulated failure")
                .doesNotContain("defaults-extra-file");

        manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setTargetOverride(restored), ProgressCallback.NOOP);
        assertThat(count(restored)).isEqualTo(2);
    }

    @Test
    void theToolIsGivenACommandLineForItsOwnVendor() throws Exception {
        Path tool = failingTool(false);

        backUp(tool, MySqlBackupSource.Strategy.AUTO);

        // The stand-in announced itself as MariaDB and wrote down what it was called with.
        String arguments = Files.readString(tool.resolveSibling("args.txt"));
        assertThat(arguments)
                .contains("--single-transaction")
                .doesNotContain("--set-gtid-purged")
                .doesNotContain("--column-statistics");
    }

    @Test
    void aToolThatFailedPartWayIsNotReplaced() throws Exception {
        // Its output is already in the stream; a JDBC dump after it would not be a dump.
        BackupRecord record = backUp(failingTool(true), MySqlBackupSource.Strategy.AUTO);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("simulated failure");
    }

    @Test
    void aToolThatHangsIsKilledByTheJobTimeoutAndNotReplaced() throws Exception {
        // Writes nothing and never ends, like mysqldump waiting on a locked table.
        Path tool = hangingTool(false);

        long started = System.nanoTime();
        BackupRecord record = backUp(tool, MySqlBackupSource.Strategy.AUTO, Duration.ofSeconds(2));
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("Timed out after 2s");
        // A timeout is not a broken tool: no JDBC dump is started in its place.
        assertThat(record.getAttributes()).doesNotContainKey(MySqlBackupSource.ATTR_NATIVE_TOOL_ERROR);
        assertThat(millis).isLessThan(8_000);
    }

    @Test
    void aToolWhoseVersionProbeHangsCountsAsMissing() throws Exception {
        // Found in review of PR #30: the probe read the tool's output to the end before its 10 s
        // timeout applied, so a tool that hung on --version held the backup indefinitely.
        Path tool = hangingTool(true);

        long started = System.nanoTime();
        BackupRecord record = backUp(tool, MySqlBackupSource.Strategy.AUTO);
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes()).containsEntry("dumpStrategy", "jdbc");
        assertThat(millis).isLessThan(25_000);
    }

    @Test
    void aFailingToolIsNotReplacedWhenTheToolWasAskedFor() throws Exception {
        BackupRecord record = backUp(failingTool(false), MySqlBackupSource.Strategy.NATIVE_TOOL);

        assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
        assertThat(record.getErrorMessage()).contains("simulated failure");
    }

    // ----------------------------------------------------------------- helpers

    private BackupRecord backUp(Path tool, MySqlBackupSource.Strategy strategy) {
        return backUp(tool, strategy, null);
    }

    private BackupRecord backUp(Path tool, MySqlBackupSource.Strategy strategy, Duration timeout) {
        MySqlConfig config = server.config(database)
                .setMysqldumpPath(tool.toString())
                // No client either, so the restore of a fallback dump goes over JDBC too.
                .setMysqlClientPath(temp.resolve("no-such-client").toString());
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder(JOB)
                        .source(new MySqlBackupSource(config, strategy))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .maxRetries(0)
                        .timeout(timeout)
                        .build())
                .build();
        return manager.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
    }

    /**
     * A {@code mysqldump} that reports itself as MariaDB 10.11, records its arguments beside
     * itself in {@code args.txt}, and exits with an error, after one line of output when
     * {@code writesFirst}.
     */
    private Path failingTool(boolean writesFirst) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("tools"));
        if (WINDOWS) {
            Path script = dir.resolve("mysqldump.cmd");
            Files.writeString(script, String.join("\r\n",
                    "@echo off",
                    "if \"%~1\"==\"--version\" goto version",
                    "echo %* > \"%~dp0args.txt\"",
                    writesFirst ? "echo -- MariaDB dump 10.19" : "rem nothing on stdout",
                    "1>&2 echo mysqldump: simulated failure",
                    "exit /b 2",
                    ":version",
                    "echo mysqldump  Ver 10.19 Distrib 10.11.6-MariaDB, for Win64 [AMD64]",
                    "exit /b 0",
                    ""));
            return script;
        }
        Path script = dir.resolve("mysqldump");
        Files.writeString(script, String.join("\n",
                "#!/bin/sh",
                "if [ \"$1\" = \"--version\" ]; then",
                "  echo 'mysqldump  Ver 10.19 Distrib 10.11.6-MariaDB, for debian-linux-gnu (x86_64)'",
                "  exit 0",
                "fi",
                "echo \"$@\" > \"$(dirname \"$0\")/args.txt\"",
                writesFirst ? "echo '-- MariaDB dump 10.19'" : ": nothing on stdout",
                "echo 'mysqldump: simulated failure' 1>&2",
                "exit 2",
                ""));
        assertThat(script.toFile().setExecutable(true)).isTrue();
        return script;
    }

    /**
     * A {@code mysqldump} that sleeps with its output pipe open: when dumping, or already when
     * asked for {@code --version} if {@code onVersion}.
     */
    private Path hangingTool(boolean onVersion) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("hanging"));
        if (WINDOWS) {
            String sleep = "powershell -NoProfile -Command Start-Sleep -Seconds 120";
            Path script = dir.resolve("mysqldump.cmd");
            Files.writeString(script, String.join("\r\n",
                    "@echo off",
                    "if \"%~1\"==\"--version\" goto version",
                    onVersion ? "exit /b 2" : sleep,
                    "exit /b 0",
                    ":version",
                    onVersion ? sleep : "rem answers at once",
                    "echo mysqldump  Ver 8.0.31 for Win64 on x86_64 (MySQL Community Server - GPL)",
                    "exit /b 0",
                    ""));
            return script;
        }
        Path script = dir.resolve("mysqldump");
        Files.writeString(script, String.join("\n",
                "#!/bin/sh",
                "if [ \"$1\" = \"--version\" ]; then",
                onVersion ? "  sleep 120" : "  : answers at once",
                "  echo 'mysqldump  Ver 8.0.31 for Linux on x86_64 (MySQL Community Server - GPL)'",
                "  exit 0",
                "fi",
                onVersion ? "exit 2" : "sleep 120",
                "echo done",
                ""));
        assertThat(script.toFile().setExecutable(true)).isTrue();
        return script;
    }

    private long count(String db) throws SQLException {
        try (Connection connection = server.connect(db);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM customers")) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
