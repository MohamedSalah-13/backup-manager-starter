package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import io.github.mohamedsalah13.backupmanager.core.util.CountingOutputStream;
import io.github.mohamedsalah13.backupmanager.core.util.FileNames;
import io.github.mohamedsalah13.backupmanager.core.util.ProcessRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Backs up and restores a MySQL or MariaDB database.
 *
 * <p>Two strategies are available. {@link Strategy#NATIVE_TOOL} shells out to
 * {@code mysqldump}, which is fastest and most faithful. {@link Strategy#JDBC} generates
 * an equivalent script over the JDBC connection, which needs nothing installed on the
 * machine — the case that matters for a desktop application shipped to customers.
 *
 * <p>{@link Strategy#AUTO}, the default, probes for {@code mysqldump} once and falls back
 * to JDBC when it is not there, and also when it is there but fails before producing any
 * output.
 *
 * <p>The tools may be MySQL's or MariaDB's. They share names but not options, so the command
 * line is built for whichever is installed; see {@link MySqlToolVersion}.
 */
public class MySqlBackupSource implements BackupSource {

    private static final Logger log = LoggerFactory.getLogger(MySqlBackupSource.class);

    /** Record attribute, {@code "true"} when the JDBC dump was read in a single transaction. */
    public static final String ATTR_CONSISTENT_SNAPSHOT = "consistentSnapshot";

    /**
     * Record attribute naming the tables a JDBC dump read outside its snapshot because their
     * storage engine is not transactional, as {@code "name (ENGINE), name (ENGINE)"}. Absent
     * when every table was covered.
     */
    public static final String ATTR_NON_TRANSACTIONAL = "nonTransactionalTables";

    /** Record attribute naming the installed dump tool, e.g. {@code "MariaDB 10.11"}. */
    public static final String ATTR_DUMP_TOOL = "dumpTool";

    /**
     * Record attribute holding what {@code mysqldump} reported when {@link Strategy#AUTO} gave
     * up on it and produced the dump over JDBC instead. Absent when the tool was not tried or
     * worked.
     */
    public static final String ATTR_NATIVE_TOOL_ERROR = "nativeToolError";

    public enum Strategy {
        /** Probe for {@code mysqldump}, fall back to JDBC. */
        AUTO,
        /** Require {@code mysqldump}; fail if it is missing. */
        NATIVE_TOOL,
        /** Always generate the dump over JDBC. */
        JDBC
    }

    private final MySqlConfig config;
    private final Strategy strategy;

    /** Cached probe results; {@code null} until the first check, empty when the tool is missing. */
    private volatile Optional<MySqlToolVersion> dumpTool;
    private volatile Optional<MySqlToolVersion> clientTool;

    public MySqlBackupSource(MySqlConfig config) {
        this(config, Strategy.AUTO);
    }

    public MySqlBackupSource(MySqlConfig config, Strategy strategy) {
        this.config = config;
        this.strategy = strategy != null ? strategy : Strategy.AUTO;
    }

    @Override
    public String type() {
        return "mysql";
    }

    @Override
    public String describe() {
        return "MySQL " + config.getHost() + ":" + config.getPort() + "/" + config.getDatabase();
    }

    @Override
    public String defaultExtension() {
        return "sql";
    }

    @Override
    public Set<BackupType> supportedTypes() {
        // A logical dump is always a complete snapshot; there is no delta format here.
        return EnumSet.of(BackupType.FULL);
    }

    @Override
    public void validate() {
        config.validate();
        if (strategy == Strategy.NATIVE_TOOL && dumpTool().isEmpty()) {
            throw new BackupException.Configuration(
                    "mysqldump was not found at '" + config.getMysqldumpPath()
                            + "'. Install the MySQL client tools, set the full path with"
                            + " setMysqldumpPath(...), or switch to Strategy.JDBC.");
        }
        // Prove the credentials work now rather than at 2am.
        try (Connection connection = config.openConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("SELECT 1");
        } catch (SQLException e) {
            throw new BackupException.Configuration(
                    "Could not connect to " + describe() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public long estimateSize() {
        // information_schema sizes are approximate but good enough for a progress bar.
        String sql = "SELECT SUM(data_length + index_length) FROM information_schema.TABLES"
                + " WHERE table_schema = ?";
        try (Connection connection = config.openConnection();
             var statement = connection.prepareStatement(sql)) {
            statement.setString(1, config.getDatabase());
            try (var rs = statement.executeQuery()) {
                if (rs.next()) {
                    long bytes = rs.getLong(1);
                    // A dump is text, so it runs larger than the on-disk size; assume ~1.3x.
                    return bytes > 0 ? (long) (bytes * 1.3) : -1L;
                }
            }
        } catch (SQLException e) {
            log.debug("Could not estimate the size of {}: {}", config.getDatabase(), e.getMessage());
        }
        return -1L;
    }

    @Override
    public void dump(BackupContext ctx, OutputStream out) throws Exception {
        boolean useNative = switch (strategy) {
            case NATIVE_TOOL -> true;
            case JDBC -> false;
            case AUTO -> config.canUseNativeTools() && dumpTool().isPresent();
        };

        if (!useNative) {
            dumpWithJdbc(ctx, out);
            return;
        }

        ctx.report(BackupPhase.DUMPING, ProgressStep.MYSQLDUMP.with());
        CountingOutputStream written = new CountingOutputStream(out);
        try {
            dumpWithNativeTool(ctx, written);
        } catch (IOException toolFailure) {
            // Only while the stream is untouched: once the tool has written anything, a second
            // dump appended to it would not be a dump at all.
            if (strategy != Strategy.AUTO || written.getCount() > 0 || ctx.isCancelled()) {
                throw toolFailure;
            }
            String reason = reasonOf(toolFailure);
            log.warn("mysqldump failed before writing anything, so this backup is taken over JDBC"
                    + " instead: {}", reason);
            ctx.putAttribute(ATTR_NATIVE_TOOL_ERROR, reason);
            try {
                dumpWithJdbc(ctx, out);
            } catch (Exception jdbcFailure) {
                jdbcFailure.addSuppressed(toolFailure);
                throw jdbcFailure;
            }
        }
    }

    private void dumpWithJdbc(BackupContext ctx, OutputStream out) throws Exception {
        ctx.report(BackupPhase.DUMPING, ProgressStep.JDBC_EXPORT.with());
        // The writer must not close the stream; the engine owns it.
        PrintWriter writer = new PrintWriter(
                new OutputStreamWriter(out, StandardCharsets.UTF_8), false);
        new MySqlJdbcDumper(config).dump(ctx, writer);
        writer.flush();
    }

    /** What the tool printed, without the command line that precedes it in the message. */
    private static String reasonOf(IOException failure) {
        String message = String.valueOf(failure.getMessage());
        int firstBreak = message.indexOf('\n');
        String reason = firstBreak >= 0 && firstBreak + 1 < message.length()
                ? message.substring(firstBreak + 1)
                : message;
        reason = reason.strip();
        return reason.length() > 500 ? reason.substring(0, 500) : reason;
    }

    /**
     * The {@code mysqldump} command line for the tool that is installed.
     *
     * <p>Every option here must exist in both MySQL's and MariaDB's tool, or be guarded by
     * {@code tool}: an option the tool does not know stops it before it dumps anything.
     */
    List<String> dumpCommand(MySqlToolVersion tool, Path optionsFile) {
        List<String> command = new ArrayList<>();
        command.add(config.getMysqldumpPath());
        // Must come first: mysqldump rejects it anywhere else.
        command.add("--defaults-extra-file=" + optionsFile.toAbsolutePath());
        command.add("--host=" + config.getHost());
        command.add("--port=" + config.getPort());
        // On Unix the tools take host "localhost" to mean the local socket file and ignore the
        // port, which can reach a different server from the one the JDBC driver reaches over TCP.
        // Both vendors' tools know this option; they spell its values in lower case.
        command.add("--protocol=tcp");
        // Consistent snapshot on InnoDB without locking writers out of the application.
        command.add("--single-transaction");
        command.add("--quick");
        command.add("--hex-blob");
        command.add("--default-character-set=utf8mb4");
        if (tool.knowsSetGtidPurged()) {
            // Without it a dump from a server with GTIDs on cannot be restored into another.
            command.add("--set-gtid-purged=OFF");
        }
        if (tool.knowsColumnStatistics()) {
            // On by default in MySQL 8's tool, and it reads a table that MariaDB and MySQL 5.7
            // servers do not have, which fails the dump. All it adds is histogram statements,
            // and ANALYZE TABLE rebuilds those.
            command.add("--column-statistics=0");
        }

        if (config.isAddDropTable()) {
            command.add("--add-drop-table");
        }
        if (config.isIncludeRoutines()) {
            command.add("--routines");
        }
        if (config.isIncludeTriggers()) {
            command.add("--triggers");
        } else {
            command.add("--skip-triggers");
        }
        if (config.isIncludeEvents()) {
            command.add("--events");
        }
        if (config.isSchemaOnly()) {
            command.add("--no-data");
        }
        if (config.isDataOnly()) {
            command.add("--no-create-info");
        }
        command.addAll(config.getExtraDumpArgs());

        command.add(config.getDatabase());
        for (String table : config.getIncludeTables()) {
            command.add(table);
        }
        for (String table : config.getExcludeTables()) {
            command.add("--ignore-table=" + config.getDatabase() + "." + table);
        }
        return command;
    }

    private void dumpWithNativeTool(BackupContext ctx, OutputStream out) throws Exception {
        MySqlToolVersion tool = dumpTool().orElse(MySqlToolVersion.UNKNOWN);
        Path optionsFile = null;
        try {
            optionsFile = writeOptionsFile(ctx.getWorkDir(), tool);
            List<String> command = dumpCommand(tool, optionsFile);

            ctx.putAttribute("dumpStrategy", "mysqldump");
            ctx.putAttribute(ATTR_DUMP_TOOL, tool.describe());
            long bytes = ProcessRunner.of(command)
                    .cancelWhen(ctx::isCancelled)
                    .onBytes(written -> ctx.report(BackupPhase.DUMPING,
                            ProgressStep.DUMPED.with(ProgressMessage.size(written)), written, estimateSize()))
                    .pipeTo(out);
            ctx.putAttribute("dumpBytes", String.valueOf(bytes));

        } finally {
            FileNames.deleteQuietly(optionsFile);
        }
    }

    @Override
    public void restore(RestoreContext ctx, InputStream in) throws Exception {
        String targetDatabase = ctx.getTargetOverride() != null && !ctx.getTargetOverride().isBlank()
                ? ctx.getTargetOverride()
                : config.getDatabase();

        boolean useNative = switch (strategy) {
            case NATIVE_TOOL -> true;
            case JDBC -> false;
            case AUTO -> config.canUseNativeTools() && clientTool().isPresent();
        };

        if (ctx.isDryRun()) {
            // Read the script through without executing it, proving it decodes end to end.
            long lines = countLines(in);
            log.info("Dry run: the dump decoded cleanly, {} lines", lines);
            return;
        }

        createDatabaseIfMissing(targetDatabase);
        if (useNative) {
            ctx.report(BackupPhase.PREPARING, ProgressStep.MYSQL_CLIENT_RESTORE.with());
            restoreWithNativeTool(ctx, in, targetDatabase);
        } else {
            ctx.report(BackupPhase.PREPARING, ProgressStep.JDBC_RESTORE.with());
            restoreWithJdbc(ctx, in, targetDatabase);
        }
    }

    /**
     * A new database on the same server for a restore test, named {@code bm_restore_test_}
     * and twelve hexadecimal digits. The restore creates it, as it would a database missing
     * after a lost server, and {@link #dropScratchTarget} drops it, so the account needs to be
     * allowed both, on that name at least: {@code GRANT ALL ON `bm\_restore\_test\_%`.* TO ...}.
     */
    @Override
    public Optional<String> scratchTarget(Path workDir) {
        return Optional.of(SCRATCH_PREFIX + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12));
    }

    @Override
    public void dropScratchTarget(String database) throws SQLException {
        // Only ever a database this source named: a mistake here must not drop a real one.
        if (!database.matches(SCRATCH_PREFIX + "[0-9a-f]{12}")) {
            throw new IllegalArgumentException("Not a scratch database of a restore test: " + database);
        }
        try (Connection connection = config.openServerConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS " + SqlValueWriter.identifier(database));
        }
        log.info("Dropped {}, which a restore test had restored into", database);
    }

    static final String SCRATCH_PREFIX = "bm_restore_test_";

    /**
     * Creates the database a restore goes into when the server does not have it, as on a new
     * server after the old one was lost. A dump holds the tables, not the database around them,
     * so without this the restore stops at "Unknown database".
     *
     * <p>Asked first rather than {@code CREATE DATABASE IF NOT EXISTS}, which needs the CREATE
     * privilege even when the database is there.
     */
    private void createDatabaseIfMissing(String database) throws SQLException {
        try (Connection connection = config.openServerConnection()) {
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT SCHEMA_NAME FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = ?")) {
                query.setString(1, database);
                try (ResultSet rs = query.executeQuery()) {
                    if (rs.next()) {
                        return;
                    }
                }
            }
            log.info("The database {} does not exist on {}; creating it for the restore", database, describe());
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE DATABASE " + SqlValueWriter.identifier(database) + " CHARACTER SET utf8mb4");
            } catch (SQLException e) {
                throw new SQLException("The database " + database + " does not exist on " + describe()
                        + " and could not be created: " + e.getMessage(), e.getSQLState(), e.getErrorCode(), e);
            }
        }
    }

    private void restoreWithNativeTool(RestoreContext ctx, InputStream in, String targetDatabase)
            throws Exception {
        Path optionsFile = null;
        try {
            optionsFile = writeOptionsFile(ctx.getWorkDir(), clientTool().orElse(MySqlToolVersion.UNKNOWN));
            ProcessRunner.of(restoreCommand(optionsFile, targetDatabase, ctx.isContinueOnError()))
                    .pipeFrom(in);
        } finally {
            FileNames.deleteQuietly(optionsFile);
        }
    }

    private void restoreWithJdbc(RestoreContext ctx, InputStream in, String targetDatabase)
            throws Exception {
        // Not openConnection(): its URL names the database the backup came from, which a
        // restore onto another database or another server must not need.
        try (Connection connection = config.openServerConnection()) {
            String originalCatalog = connection.getCatalog();
            if (!targetDatabase.equals(originalCatalog)) {
                connection.setCatalog(targetDatabase);
            }
            boolean originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(true);
            try {
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16);
                SqlScriptRunner runner = new SqlScriptRunner(connection, ctx.isContinueOnError());
                runner.run(reader, ctx);
                log.info("Restore executed {} statements ({} failed and were ignored)",
                        runner.getExecuted(), runner.getFailed());
            } finally {
                connection.setAutoCommit(originalAutoCommit);
                // Blank when the connection had no database to begin with.
                if (originalCatalog != null && !originalCatalog.isBlank() && !originalCatalog.equals(targetDatabase)) {
                    // A pooled connection goes back to the application, which expects its own database.
                    connection.setCatalog(originalCatalog);
                }
            }
        }
    }

    /**
     * Writes the credentials to a {@code [client]} options file.
     *
     * <p>{@code --password=} on the command line is readable by every user on the machine
     * through the process list, so the password never appears as an argument.
     */
    private Path writeOptionsFile(Path workDir, MySqlToolVersion tool) throws IOException {
        Path dir = workDir != null ? workDir : Files.createTempDirectory("backup-mysql");
        return ProcessRunner.writeSecureOptionsFile(
                dir, "backup-mysql-" + System.nanoTime() + ".cnf", optionsFileContent(tool));
    }

    String optionsFileContent(MySqlToolVersion tool) {
        StringBuilder content = new StringBuilder("[client]\n");
        if (config.getUsername() != null) {
            content.append("user=").append(optionValue(config.getUsername())).append('\n');
        }
        if (config.getPassword() != null) {
            content.append("password=").append(optionValue(config.getPassword())).append('\n');
        }
        if (config.isUseSsl()) {
            // MariaDB's tools do not know ssl-mode and refuse to start when they see it.
            content.append(tool.isMariaDb() ? "ssl\n" : "ssl-mode=REQUIRED\n");
        }
        return content.toString();
    }

    /**
     * A value for an options file, in double quotes.
     *
     * <p>Unquoted, a {@code #} anywhere in the value starts a comment, so a password containing
     * one was cut short and the login failed with a misleading message. Inside the quotes the
     * tools read {@code \\}, {@code \"} and the control escapes below, so those are escaped.
     */
    static String optionValue(String value) {
        StringBuilder quoted = new StringBuilder(value.length() + 8).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> quoted.append("\\\\");
                case '"' -> quoted.append("\\\"");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                case '\b' -> quoted.append("\\b");
                default -> quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }

    /**
     * The client command line that replays a dump from standard input.
     *
     * <p>Read that way, both vendors' clients stop at the first failing statement unless
     * {@code --force} is given, which is what keeps a failed restore from running on into a
     * half-restored database. MariaDB's {@code --abort-source-on-error} must not be added for
     * good measure: MySQL's client does not know it and refuses to start.
     */
    List<String> restoreCommand(Path optionsFile, String targetDatabase, boolean continueOnError) {
        List<String> command = new ArrayList<>();
        command.add(config.getMysqlClientPath());
        command.add("--defaults-extra-file=" + optionsFile.toAbsolutePath());
        command.add("--host=" + config.getHost());
        command.add("--port=" + config.getPort());
        command.add("--protocol=tcp");
        command.add("--default-character-set=utf8mb4");
        if (continueOnError) {
            command.add("--force");
        }
        command.add(targetDatabase);
        return command;
    }

    private Optional<MySqlToolVersion> dumpTool() {
        Optional<MySqlToolVersion> cached = dumpTool;
        if (cached == null) {
            cached = probe(config.getMysqldumpPath());
            dumpTool = cached;
        }
        return cached;
    }

    private Optional<MySqlToolVersion> clientTool() {
        Optional<MySqlToolVersion> cached = clientTool;
        if (cached == null) {
            cached = probe(config.getMysqlClientPath());
            clientTool = cached;
        }
        return cached;
    }

    /** Runs {@code executable --version}; empty when it cannot be launched. */
    private static Optional<MySqlToolVersion> probe(String executable) {
        try {
            String output = ProcessRunner.of(executable, "--version")
                    .timeout(Duration.ofSeconds(10))
                    .captureOutput();
            MySqlToolVersion tool = MySqlToolVersion.parse(output);
            log.info("Found {} tools at '{}'", tool.describe(), executable);
            return Optional.of(tool);
        } catch (IOException e) {
            log.info("No usable tool at '{}': {}", executable, e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private static long countLines(InputStream in) throws IOException {
        long lines = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16)) {
            while (reader.readLine() != null) {
                lines++;
            }
        }
        return lines;
    }

    public MySqlConfig getConfig() {
        return config;
    }

    public Strategy getStrategy() {
        return strategy;
    }
}
