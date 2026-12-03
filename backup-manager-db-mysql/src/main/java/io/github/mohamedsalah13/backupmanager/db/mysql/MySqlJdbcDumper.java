package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Produces a {@code mysqldump}-compatible SQL script using nothing but JDBC.
 *
 * <p>This is what makes the library usable on an end user's machine. A desktop application
 * installed from an MSI has no MySQL client tools, and asking customers to install them is
 * not a plan. The output is deliberately close to what {@code mysqldump} writes, so either
 * dump can be restored by either path.
 *
 * <p>Every read runs in one {@code REPEATABLE READ} transaction opened
 * {@code WITH CONSISTENT SNAPSHOT}, the counterpart of {@code mysqldump --single-transaction}:
 * the tables are all seen as they were at the same moment, however long the dump takes and
 * whatever the application writes meanwhile. Without it each table is read at a different
 * moment, and the dump can hold an invoice without its lines. Only transactional tables
 * (InnoDB) are covered; the others are named on the record.
 */
class MySqlJdbcDumper {

    private static final Logger log = LoggerFactory.getLogger(MySqlJdbcDumper.class);

    /** Keeps generated INSERT statements from exceeding a default {@code max_allowed_packet}. */
    private static final int MAX_STATEMENT_BYTES = 900_000;

    private final MySqlConfig config;

    MySqlJdbcDumper(MySqlConfig config) {
        this.config = config;
    }

    void dump(BackupContext ctx, PrintWriter out) throws SQLException, InterruptedException {
        try (Connection connection = config.openConnection();
             // A read waiting on a locked table or a dead network never returns by itself, and
             // Java cannot interrupt a socket read. Aborting the connection fails it at once.
             BackupContext.CancelRegistration onCancel = ctx.onCancel(() -> abort(connection))) {
            // The connection may be the application's own, borrowed from its pool, so what the
            // snapshot changes on it is put back even when the dump fails.
            boolean autoCommit = connection.getAutoCommit();
            int isolation = connection.getTransactionIsolation();
            try {
                beginSnapshot(connection);
                ctx.putAttribute(MySqlBackupSource.ATTR_CONSISTENT_SNAPSHOT, "true");
                dumpInSnapshot(ctx, connection, out);
            } finally {
                endSnapshot(connection, autoCommit, isolation);
            }
        }
    }

    /**
     * Opens the transaction that every read of this dump runs in.
     *
     * <p>{@code REPEATABLE READ} alone would fix the snapshot at the first row read; asking for
     * it outright fixes it here, before the table list is taken.
     */
    private void beginSnapshot(Connection connection) throws SQLException {
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT");
        }
    }

    private static void abort(Connection connection) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException e) {
            log.debug("Could not abort the dump's connection: {}", e.toString());
        }
    }

    /** Ends the read-only transaction and returns the connection to the state it came in. */
    private void endSnapshot(Connection connection, boolean autoCommit, int isolation) {
        try {
            if (connection.isClosed()) {
                // Aborted because the run was stopped; there is nothing left to reset.
                return;
            }
            connection.rollback();
            connection.setTransactionIsolation(isolation);
            connection.setAutoCommit(autoCommit);
        } catch (SQLException e) {
            log.warn("Could not reset the connection after the dump: {}", e.getMessage());
        }
    }

    private void dumpInSnapshot(BackupContext ctx, Connection connection, PrintWriter out)
            throws SQLException, InterruptedException {
        DatabaseMetaData meta = connection.getMetaData();
        String serverVersion = meta.getDatabaseProductName() + " " + meta.getDatabaseProductVersion();
        ctx.putAttribute("serverVersion", serverVersion);
        ctx.putAttribute("dumpStrategy", "jdbc");

        writeHeader(out, serverVersion);

        List<String> tables = new ArrayList<>();
        List<String> views = new ArrayList<>();
        List<String> outsideSnapshot = new ArrayList<>();
        listTables(connection, tables, views, outsideSnapshot);
        ctx.putAttribute("tableCount", String.valueOf(tables.size()));
        ctx.putAttribute("viewCount", String.valueOf(views.size()));

        if (tables.isEmpty()) {
            log.warn("The dump of {} holds no tables: the database is empty, or the table"
                    + " filters match nothing", config.getDatabase());
        }
        if (!outsideSnapshot.isEmpty() && !config.isSchemaOnly()) {
            ctx.putAttribute(MySqlBackupSource.ATTR_NON_TRANSACTIONAL, String.join(", ", outsideSnapshot));
            log.warn("{} of {} tables are not transactional and are outside the snapshot: {}."
                            + " Rows written to them during the dump can be newer than the rest of it.",
                    outsideSnapshot.size(), tables.size(), String.join(", ", outsideSnapshot));
        }

        int index = 0;
        for (String table : tables) {
            ctx.checkCancelled();
            index++;
            ctx.report(BackupPhase.DUMPING,
                    ProgressStep.EXPORTING_TABLE.with(table, index, tables.size()),
                    index, tables.size());
            dumpTable(connection, out, table);
        }

        // Before the views: the server checks that the functions a view calls exist when the
        // view is created. A routine's body is only checked when it runs, so it can come first.
        if (config.isIncludeRoutines() && !config.isDataOnly()) {
            dumpRoutines(connection, out, "PROCEDURE");
            dumpRoutines(connection, out, "FUNCTION");
        }

        // Views come after the tables and routines they reference, and after the views they read.
        for (String view : inDependencyOrder(connection, views)) {
            ctx.checkCancelled();
            dumpView(connection, out, view);
        }

        if (config.isIncludeTriggers() && !config.isDataOnly()) {
            dumpTriggers(connection, out);
        }

        writeFooter(out);
        out.flush();
    }

    private void writeHeader(PrintWriter out, String serverVersion) {
        out.println("-- Backup Manager SQL dump (JDBC strategy)");
        out.println("-- Database: " + config.getDatabase());
        out.println("-- Server:   " + serverVersion);
        out.println("-- Written:  " + DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(ZonedDateTime.now()));
        out.println("-- Snapshot: one REPEATABLE READ transaction (transactional tables only)");
        out.println();
        // Saved and restored in the footer so a restore leaves the session as it found it.
        out.println("/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;");
        out.println("/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;");
        out.println("/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;");
        out.println("/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;");
        out.println("/*!40101 SET NAMES utf8mb4 */;");
        out.println("SET @OLD_AUTOCOMMIT=@@AUTOCOMMIT, AUTOCOMMIT=0;");
        out.println();
    }

    private void writeFooter(PrintWriter out) {
        out.println();
        out.println("COMMIT;");
        out.println("SET AUTOCOMMIT=@OLD_AUTOCOMMIT;");
        out.println("/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;");
        out.println("/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;");
        out.println("/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;");
        out.println("/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;");
        out.println();
        out.println("-- Dump complete");
    }

    /**
     * Sorts the tables that pass the filters into tables and views, and names the tables whose
     * engine the snapshot does not cover.
     *
     * <p>The server is asked directly. {@code DatabaseMetaData.getTables} takes table type names
     * that differ between drivers: MySQL Connector/J knows {@code "TABLE"} and matches nothing
     * for {@code "BASE TABLE"}, which produced a dump with no tables in it and no error.
     */
    private void listTables(Connection connection, List<String> tables, List<String> views,
                            List<String> outsideSnapshot) throws SQLException {
        Set<String> transactional = transactionalEngines(connection);
        String sql = "SELECT TABLE_NAME, TABLE_TYPE, ENGINE FROM information_schema.TABLES"
                + " WHERE TABLE_SCHEMA = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, connection.getCatalog());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString(1);
                    String type = rs.getString(2);
                    String engine = rs.getString(3);
                    if (!config.acceptsTable(name)) {
                        continue;
                    }
                    if ("VIEW".equalsIgnoreCase(type)) {
                        views.add(name);
                    } else if (isTable(type)) {
                        tables.add(name);
                        if (engine != null && !transactional.contains(engine.toLowerCase(Locale.ROOT))) {
                            outsideSnapshot.add(name + " (" + engine + ")");
                        }
                    }
                }
            }
        }
        tables.sort(String::compareTo);
        views.sort(String::compareTo);
        outsideSnapshot.sort(String::compareTo);
    }

    /**
     * Orders the views so each comes after the views it reads: the server checks a view's
     * references when it is created, so name order fails for a view that reads a later one.
     *
     * <p>{@code information_schema.VIEW_TABLE_USAGE} would say exactly which views a view reads,
     * but MariaDB and MySQL before 8.0.13 do not have it. The definitions are searched for the
     * other views' quoted names instead. A false match, such as a column named after a view,
     * only moves a view later; if the matches go round in a circle the rest keep name order.
     */
    private List<String> inDependencyOrder(Connection connection, List<String> views) throws SQLException {
        if (views.size() < 2 || config.isDataOnly()) {
            return views;
        }
        Map<String, String> definitions = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT TABLE_NAME, VIEW_DEFINITION FROM information_schema.VIEWS WHERE TABLE_SCHEMA = ?")) {
            statement.setString(1, connection.getCatalog());
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    definitions.put(rs.getString(1), rs.getString(2));
                }
            }
        }

        List<String> ordered = new ArrayList<>();
        List<String> pending = new ArrayList<>(views);
        while (!pending.isEmpty()) {
            List<String> ready = new ArrayList<>();
            for (String view : pending) {
                String definition = definitions.getOrDefault(view, "");
                boolean readsAnother = pending.stream()
                        .filter(other -> !other.equals(view))
                        .anyMatch(other -> definition.contains(SqlValueWriter.identifier(other)));
                if (!readsAnother) {
                    ready.add(view);
                }
            }
            if (ready.isEmpty()) {
                ordered.addAll(pending);
                break;
            }
            ordered.addAll(ready);
            pending.removeAll(ready);
        }
        return ordered;
    }

    /** MariaDB reports a system-versioned table under a type of its own. */
    private static boolean isTable(String type) {
        return "BASE TABLE".equalsIgnoreCase(type) || "SYSTEM VERSIONED".equalsIgnoreCase(type);
    }

    private Set<String> transactionalEngines(Connection connection) {
        Set<String> engines = new HashSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT ENGINE FROM information_schema.ENGINES WHERE TRANSACTIONS = 'YES'")) {
            while (rs.next()) {
                engines.add(rs.getString(1).toLowerCase(Locale.ROOT));
            }
        } catch (SQLException e) {
            log.debug("Could not list the transactional storage engines: {}", e.getMessage());
        }
        if (engines.isEmpty()) {
            engines.add("innodb");
        }
        return engines;
    }

    private void dumpTable(Connection connection, PrintWriter out, String table) throws SQLException {
        String quoted = SqlValueWriter.identifier(table);

        if (!config.isDataOnly()) {
            out.println();
            out.println("-- Structure for table " + quoted);
            if (config.isAddDropTable()) {
                out.println("DROP TABLE IF EXISTS " + quoted + ";");
            }
            out.println(showCreate(connection, "TABLE", quoted, 2) + ";");
        }

        if (config.isSchemaOnly()) {
            return;
        }

        out.println();
        out.println("-- Data for table " + quoted);
        out.println("LOCK TABLES " + quoted + " WRITE;");
        long rows = dumpRows(connection, out, table, quoted);
        out.println("UNLOCK TABLES;");
        log.debug("Exported {} rows from {}", rows, table);
    }

    private long dumpRows(Connection connection, PrintWriter out, String table, String quoted)
            throws SQLException {

        long rowCount = 0;
        try (Statement statement = createStreamingStatement(connection);
             ResultSet rs = statement.executeQuery("SELECT * FROM " + quoted)) {

            ResultSetMetaData meta = rs.getMetaData();
            int columns = meta.getColumnCount();

            int[] types = new int[columns + 1];
            StringBuilder columnList = new StringBuilder();
            for (int i = 1; i <= columns; i++) {
                types[i] = meta.getColumnType(i);
                if (i > 1) {
                    columnList.append(", ");
                }
                columnList.append(SqlValueWriter.identifier(meta.getColumnName(i)));
            }

            String insertPrefix = "INSERT INTO " + quoted + " (" + columnList + ") VALUES ";
            StringBuilder batch = new StringBuilder();

            while (rs.next()) {
                StringBuilder row = new StringBuilder(64);
                row.append('(');
                for (int i = 1; i <= columns; i++) {
                    if (i > 1) {
                        row.append(',');
                    }
                    row.append(SqlValueWriter.literal(rs, i, types[i]));
                }
                row.append(')');

                // Flush before the batch could exceed max_allowed_packet on the server.
                if (batch.length() > 0
                        && batch.length() + row.length() + insertPrefix.length() > MAX_STATEMENT_BYTES) {
                    out.println(insertPrefix + batch + ";");
                    batch.setLength(0);
                }
                if (batch.length() > 0) {
                    batch.append(',');
                }
                batch.append(row);
                rowCount++;
            }
            if (batch.length() > 0) {
                out.println(insertPrefix + batch + ";");
            }
        }
        return rowCount;
    }

    /**
     * Creates a statement that streams rows instead of materialising the table.
     *
     * <p>Connector/J only streams when the fetch size is {@code Integer.MIN_VALUE}, which
     * other drivers reject outright — hence the attempt-and-fall-back. Without this a
     * multi-gigabyte table is read entirely into the heap.
     */
    private Statement createStreamingStatement(Connection connection) throws SQLException {
        Statement statement = connection.createStatement(
                ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
        try {
            statement.setFetchSize(Integer.MIN_VALUE);
        } catch (SQLException e) {
            log.debug("Driver rejected streaming fetch size; using {} instead", config.getFetchSize());
            statement.setFetchSize(config.getFetchSize());
        }
        return statement;
    }

    private void dumpView(Connection connection, PrintWriter out, String view) throws SQLException {
        if (config.isDataOnly()) {
            return;
        }
        String quoted = SqlValueWriter.identifier(view);
        out.println();
        out.println("-- Definition for view " + quoted);
        out.println("DROP VIEW IF EXISTS " + quoted + ";");
        out.println(showCreate(connection, "VIEW", quoted, 2) + ";");
    }

    private void dumpTriggers(Connection connection, PrintWriter out) throws SQLException {
        List<String[]> triggers = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SHOW TRIGGERS")) {
            while (rs.next()) {
                triggers.add(new String[]{rs.getString("Trigger"), rs.getString("Table")});
            }
        } catch (SQLException e) {
            log.warn("Could not list triggers: {}", e.getMessage());
            return;
        }

        for (String[] trigger : triggers) {
            if (!config.acceptsTable(trigger[1])) {
                continue;
            }
            String quoted = SqlValueWriter.identifier(trigger[0]);
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SHOW CREATE TRIGGER " + quoted)) {
                if (rs.next()) {
                    out.println();
                    out.println("-- Trigger " + quoted);
                    out.println("DROP TRIGGER IF EXISTS " + quoted + ";");
                    out.println("DELIMITER ;;");
                    out.println(rs.getString("SQL Original Statement") + ";;");
                    out.println("DELIMITER ;");
                }
            } catch (SQLException e) {
                log.warn("Could not export trigger {}: {}", trigger[0], e.getMessage());
            }
        }
    }

    private void dumpRoutines(Connection connection, PrintWriter out, String kind) throws SQLException {
        List<String> names = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SHOW " + kind + " STATUS WHERE Db = " + SqlValueWriter.quote(connection.getCatalog()))) {
            while (rs.next()) {
                names.add(rs.getString("Name"));
            }
        } catch (SQLException e) {
            log.warn("Could not list {}s: {}", kind.toLowerCase(java.util.Locale.ROOT), e.getMessage());
            return;
        }

        for (String name : names) {
            String quoted = SqlValueWriter.identifier(name);
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SHOW CREATE " + kind + " " + quoted)) {
                if (rs.next()) {
                    String body = rs.getString("Create " + capitalise(kind));
                    if (body == null || body.isBlank()) {
                        continue;
                    }
                    out.println();
                    out.println("-- " + capitalise(kind) + " " + quoted);
                    out.println("DROP " + kind + " IF EXISTS " + quoted + ";");
                    // Routine bodies contain semicolons, so the client delimiter must change.
                    out.println("DELIMITER ;;");
                    out.println(body + ";;");
                    out.println("DELIMITER ;");
                }
            } catch (SQLException e) {
                log.warn("Could not export {} {}: {}", kind, name, e.getMessage());
            }
        }
    }

    private String showCreate(Connection connection, String kind, String quotedName, int column)
            throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SHOW CREATE " + kind + " " + quotedName)) {
            if (rs.next()) {
                return rs.getString(column);
            }
        }
        throw new SQLException("SHOW CREATE " + kind + " " + quotedName + " returned nothing");
    }

    private static String capitalise(String value) {
        return value.charAt(0) + value.substring(1).toLowerCase(java.util.Locale.ROOT);
    }
}
