package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The JDBC dump against a real MySQL server that is being written to while it is read.
 *
 * <p>Every invoice is written in one transaction together with its lines, and its total is the
 * sum of those lines. A dump that reads the two tables at different moments breaks that: it
 * holds an invoice without its lines, or lines without their invoice.
 */
class MySqlJdbcSnapshotTest {

    private static final String JOB = "sales";

    @TempDir
    Path temp;

    MySqlTestServer.Server server;
    String database;
    String restored;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws SQLException {
        server = findServer();
        database = server.createDatabase();
        restored = server.createDatabase();
        try (Connection connection = server.connect(database);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE invoices ("
                    + " id INT PRIMARY KEY,"
                    + " total DECIMAL(12,2) NOT NULL) ENGINE=InnoDB");
            statement.execute("CREATE TABLE invoice_lines ("
                    + " id INT AUTO_INCREMENT PRIMARY KEY,"
                    + " invoice_id INT NOT NULL,"
                    + " amount DECIMAL(12,2) NOT NULL,"
                    + " FOREIGN KEY (invoice_id) REFERENCES invoices (id)) ENGINE=InnoDB");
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
    void tablesAndViewsBothReachTheDump() throws Exception {
        // With MySQL's own driver the dump used to list no tables at all, and still succeed.
        try (Connection connection = server.connect(database);
             Statement statement = connection.createStatement()) {
            writeInvoice(connection, 1);
            statement.execute("CREATE VIEW invoice_totals AS SELECT id, total FROM invoices");
        }

        BackupRecord record = backUp(ProgressCallback.NOOP);

        assertThat(record.getAttributes())
                .containsEntry("tableCount", "2")
                .containsEntry("viewCount", "1");

        restoreInto(restored, record);
        assertThat(count(restored, "invoices")).isEqualTo(1);
        assertThat(count(restored, "invoice_lines")).isEqualTo(3);
        assertThat(count(restored, "invoice_totals")).isEqualTo(1);
    }

    @Test
    void anInvoiceCommittedBetweenTwoTablesIsNotHalfInTheDump() throws Exception {
        try (Connection application = server.connect(database)) {
            seedInvoices(application, 20);

            // The dump reports each table before it reads it. The second report is the moment
            // one table has been read and the other has not: the application sells then.
            AtomicBoolean sold = new AtomicBoolean();
            ProgressCallback sellBetweenTables = progress -> {
                if (progress.phase() == BackupPhase.DUMPING && progress.processedBytes() == 2
                        && sold.compareAndSet(false, true)) {
                    try {
                        writeInvoice(application, 1000);
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                }
            };

            BackupRecord record = backUp(sellBetweenTables);
            assertThat(sold).as("the write happened while the dump was running").isTrue();

            restoreInto(restored, record);
        }

        assertThat(brokenInvoices(restored)).isZero();
        // The snapshot was taken before the sale, so the sale is in neither table.
        assertThat(count(restored, "invoices")).isEqualTo(20);
        assertThat(count(restored, "invoice_lines")).isEqualTo(60);
    }

    @Test
    void aDumpTakenWhileTheApplicationKeepsSellingRestoresConsistent() throws Exception {
        try (Connection seed = server.connect(database)) {
            seedInvoices(seed, 300);
        }

        AtomicBoolean stop = new AtomicBoolean();
        AtomicInteger written = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread application = new Thread(() -> {
            try (Connection connection = server.connect(database)) {
                for (int id = 10_000; !stop.get(); id++) {
                    writeInvoice(connection, id);
                    written.incrementAndGet();
                }
            } catch (Throwable e) {
                failure.set(e);
            }
        }, "application");
        application.start();

        BackupRecord record;
        int before;
        int after;
        try {
            while (written.get() < 20 && application.isAlive()) {
                Thread.sleep(10);
            }
            before = written.get();
            record = backUp(ProgressCallback.NOOP);
            after = written.get();
        } finally {
            stop.set(true);
            application.join(10_000);
        }

        assertThat(failure.get()).isNull();
        assertThat(after).as("invoices written while the dump ran").isGreaterThan(before);

        restoreInto(restored, record);

        assertThat(count(restored, "invoices")).isGreaterThanOrEqualTo(300 + before);
        assertThat(brokenInvoices(restored)).isZero();
    }

    @Test
    void aDumpWaitingOnALockedTableIsStoppedByTheJobTimeout() throws Exception {
        try (Connection application = server.connect(database);
             Statement statement = application.createStatement()) {
            seedInvoices(application, 3);
            // What a long ALTER TABLE or an application holding LOCK TABLES does to a dump:
            // it waits, and on its own it would wait for a year (lock_wait_timeout).
            statement.execute("LOCK TABLES invoices WRITE");

            long started = System.nanoTime();
            BackupRecord record = backUpWithin(Duration.ofSeconds(2));
            long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

            assertThat(record.getStatus()).isEqualTo(BackupStatus.FAILED);
            assertThat(record.getErrorMessage()).contains("Timed out after 2s");
            // Freed by aborting its connection: a thread interrupt cannot reach a socket read.
            assertThat(millis).isLessThan(6_000);

            statement.execute("UNLOCK TABLES");
        }
        // The lock is gone, and so is the stuck dump: the job runs again.
        assertThat(backUp(ProgressCallback.NOOP).getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    @Test
    void tablesTheSnapshotCannotCoverAreNamedOnTheRecord() throws Exception {
        try (Connection connection = server.connect(database);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE audit_log (id INT PRIMARY KEY, note VARCHAR(50)) ENGINE=MyISAM");
            statement.execute("INSERT INTO audit_log VALUES (1, 'opened')");
        }

        BackupRecord record = backUp(ProgressCallback.NOOP);

        assertThat(record.getAttributes())
                .containsEntry("consistentSnapshot", "true")
                .containsEntry("nonTransactionalTables", "audit_log (MyISAM)");

        // Named, not left out: the table is still in the dump.
        restoreInto(restored, record);
        assertThat(count(restored, "audit_log")).isEqualTo(1);
    }

    @Test
    void aDatabaseOfTransactionalTablesReportsNothingLeftOut() throws Exception {
        BackupRecord record = backUp(ProgressCallback.NOOP);

        assertThat(record.getAttributes())
                .containsEntry("consistentSnapshot", "true")
                .doesNotContainKey("nonTransactionalTables");
    }

    @Test
    void aBorrowedConnectionIsHandedBackAsItWasFound() throws Exception {
        try (Connection pooled = server.connect(database)) {
            writeInvoice(pooled, 1);
            pooled.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);

            MySqlConfig config = MySqlConfig.fromDataSource(lending(pooled), database);
            BackupContext ctx = new BackupContext(JOB, BackupType.FULL, temp,
                    ProgressCallback.NOOP, new AtomicBoolean(), null);
            StringWriter dump = new StringWriter();
            new MySqlJdbcDumper(config).dump(ctx, new PrintWriter(dump));

            assertThat(dump.toString()).contains("INSERT INTO `invoices`");
            assertThat(pooled.isClosed()).isFalse();
            assertThat(pooled.getAutoCommit()).isTrue();
            assertThat(pooled.getTransactionIsolation()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            // A snapshot left open would keep the application reading old rows through this
            // connection, and keep the server from purging them.
            try (Statement statement = pooled.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM information_schema.INNODB_TRX"
                         + " WHERE trx_mysql_thread_id = CONNECTION_ID()")) {
                rs.next();
                assertThat(rs.getInt(1)).as("transactions left open on the connection").isZero();
            }
        }
    }

    // ----------------------------------------------------------------- helpers

    BackupRecord backUp(ProgressCallback progress) {
        return backUp(server.config(database), progress);
    }

    BackupRecord backUp(MySqlConfig config, ProgressCallback progress) {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder(JOB)
                        .source(new MySqlBackupSource(config, MySqlBackupSource.Strategy.JDBC))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .maxRetries(0)
                        .build())
                .build();
        BackupRecord record = manager.backupNow(JOB, BackupType.FULL, progress);
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        return record;
    }

    /** One JDBC backup under a job timeout, whatever its outcome. */
    BackupRecord backUpWithin(Duration timeout) {
        BackupManager timed = BackupManager.builder()
                .storageRoot(temp.resolve("mgr-timed"))
                .job(BackupJob.builder(JOB)
                        .source(new MySqlBackupSource(server.config(database), MySqlBackupSource.Strategy.JDBC))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups-timed")))
                        .timeout(timeout)
                        .maxRetries(0)
                        .build())
                .build();
        try {
            return timed.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
        } finally {
            timed.close();
        }
    }

    void restoreInto(String target, BackupRecord record) {
        manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setTargetOverride(target), ProgressCallback.NOOP);
    }

    /** Invoices 1 to {@code count} with their lines, in two statements rather than five each. */
    static void seedInvoices(Connection connection, int count) throws SQLException {
        StringBuilder invoices = new StringBuilder("INSERT INTO invoices (id, total) VALUES ");
        StringBuilder lines = new StringBuilder("INSERT INTO invoice_lines (invoice_id, amount) VALUES ");
        for (int id = 1; id <= count; id++) {
            String separator = id == 1 ? "" : ",";
            invoices.append(separator).append('(').append(id).append(", 60.00)");
            lines.append(separator)
                    .append('(').append(id).append(", 10),(").append(id).append(", 20),(").append(id).append(", 30)");
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(invoices.toString());
            statement.execute(lines.toString());
        }
    }

    /** One invoice of three lines, written the way an application would: all or nothing. */
    static void writeInvoice(Connection connection, int id) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (PreparedStatement invoice = connection.prepareStatement(
                "INSERT INTO invoices (id, total) VALUES (?, 60.00)");
             PreparedStatement line = connection.prepareStatement(
                     "INSERT INTO invoice_lines (invoice_id, amount) VALUES (?, ?)")) {
            invoice.setInt(1, id);
            invoice.executeUpdate();
            for (int amount = 10; amount <= 30; amount += 10) {
                line.setInt(1, id);
                line.setInt(2, amount);
                line.executeUpdate();
            }
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    /** Invoices whose total is not the sum of their lines, plus lines that belong to no invoice. */
    long brokenInvoices(String db) throws SQLException {
        return queryLong(db, "SELECT"
                + " (SELECT COUNT(*) FROM invoices i WHERE i.total <>"
                + "   (SELECT COALESCE(SUM(l.amount), 0) FROM invoice_lines l WHERE l.invoice_id = i.id))"
                + " + (SELECT COUNT(*) FROM invoice_lines l WHERE NOT EXISTS"
                + "   (SELECT 1 FROM invoices i WHERE i.id = l.invoice_id))");
    }

    long count(String db, String table) throws SQLException {
        return queryLong(db, "SELECT COUNT(*) FROM " + table);
    }

    private long queryLong(String db, String sql) throws SQLException {
        try (Connection connection = server.connect(db);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    /** A pool of one: lends the same connection every time and ignores {@code close()}. */
    private static DataSource lending(Connection connection) {
        Connection lent = (Connection) Proxy.newProxyInstance(
                MySqlJdbcSnapshotTest.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("close")) {
                        return null;
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        return (DataSource) Proxy.newProxyInstance(
                MySqlJdbcSnapshotTest.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) {
                        return lent;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
