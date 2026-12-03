package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import io.github.mohamedsalah13.backupmanager.core.util.ProcessRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A whole database out and back in, through each dump path, against a real server.
 *
 * <p>The database holds what a small business application has: Arabic names and characters
 * outside the Basic Multilingual Plane, binary columns holding every byte value, a trigger that
 * keeps an audit trail, a procedure, a function, a view that calls it and a view on that view.
 * The source database is dropped before the restore, as it would be after a lost disk, so
 * nothing in the restored copy can quietly lean on the original.
 */
class MySqlRoundTripTest {

    private static final String JOB = "shop";
    private static final String ARABIC = "شركة النور للتجارة والمقاولات";
    private static final String BEYOND_BMP = "مقهى ☕ الإيصال 🧾";
    private static final String AWKWARD = "O'Brien; -- not a comment \\ \"quoted\"\nsecond line";

    @TempDir
    Path temp;

    private MySqlTestServer.Server server;
    private String source;
    private String restored;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws SQLException {
        server = findServer();
        source = server.createDatabase();
        restored = server.createDatabase();
        try (Connection connection = server.connect(source);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customers ("
                    + " id INT PRIMARY KEY,"
                    + " name VARCHAR(200) NOT NULL,"
                    + " logo LONGBLOB,"
                    + " balance DECIMAL(12,2) NOT NULL DEFAULT 0) ENGINE=InnoDB");
            statement.execute("CREATE TABLE invoices ("
                    + " id INT PRIMARY KEY,"
                    + " customer_id INT NOT NULL,"
                    + " total DECIMAL(12,2) NOT NULL) ENGINE=InnoDB");
            statement.execute("CREATE TABLE audit ("
                    + " id INT AUTO_INCREMENT PRIMARY KEY,"
                    + " invoice_id INT NOT NULL,"
                    + " action VARCHAR(20) NOT NULL) ENGINE=InnoDB");
            statement.execute("CREATE TRIGGER invoices_audit AFTER INSERT ON invoices FOR EACH ROW"
                    + " INSERT INTO audit (invoice_id, action) VALUES (NEW.id, 'created')");
            statement.execute("CREATE PROCEDURE add_invoice(IN p_id INT, IN p_customer INT, IN p_total DECIMAL(12,2))"
                    + " BEGIN"
                    + "   INSERT INTO invoices VALUES (p_id, p_customer, p_total);"
                    + "   UPDATE customers SET balance = balance + p_total WHERE id = p_customer;"
                    + " END");
            statement.execute("CREATE FUNCTION with_vat(amount DECIMAL(12,2)) RETURNS DECIMAL(12,2)"
                    + " DETERMINISTIC RETURN ROUND(amount * 1.14, 2)");
            statement.execute("CREATE VIEW invoice_totals AS SELECT id, with_vat(total) AS gross FROM invoices");
            // Sorts before the view it reads, so a dump in name order would create it too early.
            statement.execute("CREATE VIEW big_invoices AS SELECT id FROM invoice_totals WHERE gross > 100");
        }
        try (Connection connection = server.connect(source);
             PreparedStatement insert = connection.prepareStatement(
                     "INSERT INTO customers (id, name, logo) VALUES (?, ?, ?)")) {
            insertCustomer(insert, 1, ARABIC, everyByte());
            insertCustomer(insert, 2, BEYOND_BMP, new byte[0]);
            insertCustomer(insert, 3, AWKWARD, null);
        }
        try (Connection connection = server.connect(source);
             Statement statement = connection.createStatement()) {
            statement.execute("CALL add_invoice(1, 1, 100.00)");
            statement.execute("CALL add_invoice(2, 2, 250.50)");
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
            server.dropDatabase(source);
            server.dropDatabase(restored);
        }
    }

    @ParameterizedTest
    @EnumSource(value = MySqlBackupSource.Strategy.class, names = {"JDBC", "NATIVE_TOOL"})
    void everythingComesBackAfterTheSourceIsGone(MySqlBackupSource.Strategy strategy) throws Exception {
        BackupRecord record = backUp(strategy);
        server.dropDatabase(source);

        manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setTargetOverride(restored), ProgressCallback.NOOP);

        assertRestored(restored);
    }

    @ParameterizedTest
    @EnumSource(value = MySqlBackupSource.Strategy.class, names = {"JDBC", "NATIVE_TOOL"})
    void aServerWithoutTheDatabaseGetsItBack(MySqlBackupSource.Strategy strategy) throws Exception {
        // A new server after the old one was lost: the database the backup came from is not there.
        BackupRecord record = backUp(strategy);
        server.dropDatabase(source);

        manager.restore(record.getId(), new RestoreEngine.RestoreOptions(), ProgressCallback.NOOP);

        assertRestored(source);
    }

    @ParameterizedTest
    @EnumSource(value = MySqlBackupSource.Strategy.class, names = {"JDBC", "NATIVE_TOOL"})
    void aRestoreTestRestoresIntoAScratchDatabaseThenDropsIt(MySqlBackupSource.Strategy strategy) throws Exception {
        BackupRecord record = backUp(strategy);
        try (Connection connection = server.connect(source);
             Statement statement = connection.createStatement()) {
            statement.execute("CALL add_invoice(9, 3, 5.00)");
        }
        List<String> scratch = new CopyOnWriteArrayList<>();
        ProgressCallback progress = p -> {
            if (p.message() != null && p.message().step() == ProgressStep.RESTORING_TO_SCRATCH) {
                scratch.add(String.valueOf(p.message().args().get(0)));
            }
        };

        RestoreTest result = manager.testRestore(record.getId(), RestoreTest.Method.SCRATCH, progress);

        assertThat(result.passed()).as(String.valueOf(result.error())).isTrue();
        assertThat(result.method()).isEqualTo(RestoreTest.Method.SCRATCH);
        assertThat(scratch).singleElement().asString().matches("bm_restore_test_[0-9a-f]{12}");
        try (Connection connection = server.connect(source);
             Statement statement = connection.createStatement()) {
            assertThat(rows(statement, "SELECT SCHEMA_NAME FROM information_schema.SCHEMATA"
                    + " WHERE SCHEMA_NAME LIKE 'bm!_restore!_test!_%' ESCAPE '!'"))
                    .as("the scratch database is dropped").isEmpty();
            assertThat(rows(statement, "SELECT id FROM invoices WHERE id = 9"))
                    .as("the source keeps what changed after the backup").containsExactly(List.of("9"));
        }
    }

    private void assertRestored(String database) throws SQLException {
        try (Connection connection = server.connect(database);
             Statement statement = connection.createStatement()) {
            assertThat(rows(statement, "SELECT id, name, HEX(logo), balance FROM customers ORDER BY id"))
                    .containsExactly(
                            List.of("1", ARABIC, hex(everyByte()), "100.00"),
                            List.of("2", BEYOND_BMP, "", "250.50"),
                            List.of("3", AWKWARD, "<null>", "0.00"));
            // Loading the rows must not have fired the trigger a second time.
            assertThat(rows(statement, "SELECT invoice_id, action FROM audit ORDER BY id"))
                    .containsExactly(List.of("1", "created"), List.of("2", "created"));

            statement.execute("CALL add_invoice(3, 1, 10.00)");

            assertThat(rows(statement, "SELECT invoice_id FROM audit WHERE invoice_id = 3"))
                    .as("the trigger after the restore").containsExactly(List.of("3"));
            assertThat(rows(statement, "SELECT balance FROM customers WHERE id = 1"))
                    .as("the procedure after the restore").containsExactly(List.of("110.00"));
            assertThat(rows(statement, "SELECT id, gross FROM invoice_totals ORDER BY id"))
                    .as("the view and the function it calls")
                    .containsExactly(List.of("1", "114.00"), List.of("2", "285.57"), List.of("3", "11.40"));
            assertThat(rows(statement, "SELECT id FROM big_invoices ORDER BY id"))
                    .as("a view that reads another view")
                    .containsExactly(List.of("1"), List.of("2"));
            assertThat(rows(statement, "SELECT ROUTINE_TYPE, ROUTINE_NAME FROM information_schema.ROUTINES"
                    + " WHERE ROUTINE_SCHEMA = DATABASE() ORDER BY ROUTINE_NAME"))
                    .containsExactly(List.of("PROCEDURE", "add_invoice"), List.of("FUNCTION", "with_vat"));
        }
    }

    private BackupRecord backUp(MySqlBackupSource.Strategy strategy) {
        MySqlConfig config = server.config(source);
        if (strategy == MySqlBackupSource.Strategy.NATIVE_TOOL) {
            String mysqldump = System.getProperty("backup.test.mysqldump", "mysqldump");
            String mysqlClient = System.getProperty("backup.test.mysqlclient", "mysql");
            Assumptions.assumeTrue(ProcessRunner.isAvailable(mysqldump, "--version")
                            && ProcessRunner.isAvailable(mysqlClient, "--version"),
                    "mysqldump and the mysql client are not installed");
            config.setMysqldumpPath(mysqldump).setMysqlClientPath(mysqlClient);
        }
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder(JOB)
                        .source(new MySqlBackupSource(config, strategy))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .maxRetries(0)
                        .build())
                .build();
        BackupRecord record = manager.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
        assertThat(record.getStatus()).as(String.valueOf(record.getErrorMessage())).isEqualTo(BackupStatus.SUCCESS);
        return record;
    }

    private static void insertCustomer(PreparedStatement insert, int id, String name, byte[] logo)
            throws SQLException {
        insert.setInt(1, id);
        insert.setString(2, name);
        insert.setBytes(3, logo);
        insert.executeUpdate();
    }

    private static byte[] everyByte() {
        byte[] bytes = new byte[512];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        return bytes;
    }

    private static String hex(byte[] bytes) {
        StringBuilder hex = new StringBuilder();
        for (byte b : bytes) {
            hex.append(String.format("%02X", b));
        }
        return hex.toString();
    }

    private static List<List<String>> rows(Statement statement, String sql) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        try (ResultSet rs = statement.executeQuery(sql)) {
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= columns; i++) {
                    Object value = rs.getObject(i);
                    row.add(value == null ? "<null>"
                            : value instanceof BigDecimal d ? d.toPlainString() : rs.getString(i));
                }
                rows.add(row);
            }
        }
        return rows;
    }
}
