package io.github.mohamedsalah13.backupmanager.cli;

import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.db.file.DerbyBackupSource;
import io.github.mohamedsalah13.backupmanager.db.file.H2BackupSource;
import io.github.mohamedsalah13.backupmanager.db.file.SqliteBackupSource;
import io.github.mohamedsalah13.backupmanager.db.mysql.MySqlBackupSource;
import io.github.mohamedsalah13.backupmanager.db.mysql.MySqlConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Where a restore goes, for the kind of source that made the backup: the source that reads the
 * payload back, the target override it is given, and whether something is already there.
 *
 * @param source    restores the payload; built for the target, since the original is unknown here
 * @param override  passed to the source as the restore's target
 * @param existing  what is already at the target, or null when nothing is
 */
record RestoreTarget(BackupSource source, String override, String existing) {

    static final List<String> TYPES = List.of("files", "sqlite", "h2", "derby", "mysql");

    /**
     * @param sourceType  {@code files}, {@code sqlite}, {@code h2}, {@code derby} or {@code mysql}
     * @param to          a folder, a file, or a JDBC URL, as the type needs
     * @param h2Format    {@code SQL_SCRIPT} or {@code NATIVE_ZIP}, as the H2 backup recorded it
     */
    static RestoreTarget of(String sourceType, String to, String h2Format, String dbUser,
                            Secrets secrets, String dbPasswordVariable) throws IOException, SQLException {
        return switch (sourceType.toLowerCase(Locale.ROOT)) {
            case "files" -> {
                Path folder = Path.of(to).toAbsolutePath().normalize();
                yield new RestoreTarget(new FileSystemBackupSource(folder), folder.toString(),
                        nonEmptyFolder(folder) ? "the folder " + folder + " is not empty" : null);
            }
            case "derby" -> {
                Path folder = Path.of(to).toAbsolutePath().normalize();
                yield new RestoreTarget(new DerbyBackupSource("jdbc:derby:" + folder, folder.getFileName().toString(),
                        null, null), folder.toString(),
                        nonEmptyFolder(folder) ? "the folder " + folder + " is not empty" : null);
            }
            case "sqlite" -> {
                Path database = Path.of(to).toAbsolutePath().normalize();
                if (Files.isDirectory(database)) {
                    throw new UsageException("A SQLite backup restores into a database file, and " + database
                            + " is a folder");
                }
                yield new RestoreTarget(new SqliteBackupSource(database), database.toString(),
                        Files.exists(database) ? "the file " + database + " exists" : null);
            }
            case "h2" -> h2(to, h2Format, dbUser, secrets, dbPasswordVariable);
            case "mysql" -> mysql(to, dbUser, secrets, dbPasswordVariable);
            default -> throw new UsageException("Unknown source type '" + sourceType + "'; use one of " + TYPES);
        };
    }

    private static RestoreTarget h2(String url, String format, String dbUser, Secrets secrets,
                                    String dbPasswordVariable) {
        if (!url.startsWith("jdbc:h2:")) {
            throw new UsageException("An H2 backup restores into a database named by its JDBC URL, such as"
                    + " jdbc:h2:file:/data/orders, and '" + url + "' is not one");
        }
        if ("NATIVE_ZIP".equals(format)) {
            throw new UsageException("This H2 backup is the database's own files in a ZIP archive. Use extract"
                    + " to write the archive, then unzip it into the database's folder while nothing has the"
                    + " database open.");
        }
        String user = dbUser != null ? dbUser : "sa";
        String password = secrets.databasePassword(dbPasswordVariable, user);
        Path file = h2File(url);
        String existing;
        if (file != null) {
            existing = Files.exists(file) ? "the H2 database " + file + " exists" : null;
        } else {
            // A server or an in-memory database: whether it holds anything cannot be told
            // without connecting, and connecting may create it.
            existing = "the database at " + url + " may hold data, which cannot be checked without changing it";
        }
        return new RestoreTarget(new H2BackupSource(url, user, password), url, existing);
    }

    /** The {@code .mv.db} file an embedded H2 URL stands for, or null for a server or memory URL. */
    static Path h2File(String url) {
        String rest = url.substring("jdbc:h2:".length());
        int options = rest.indexOf(';');
        if (options >= 0) {
            rest = rest.substring(0, options);
        }
        if (rest.startsWith("mem:") || rest.startsWith("tcp:") || rest.startsWith("ssl:")
                || rest.startsWith("zip:")) {
            return null;
        }
        if (rest.startsWith("file:")) {
            rest = rest.substring("file:".length());
        }
        if (rest.startsWith("~")) {
            rest = System.getProperty("user.home") + rest.substring(1);
        }
        return Path.of(rest + ".mv.db").toAbsolutePath().normalize();
    }

    private static RestoreTarget mysql(String url, String dbUser, Secrets secrets, String dbPasswordVariable)
            throws SQLException {
        if (!url.startsWith("jdbc:mysql://")) {
            throw new UsageException("A MySQL or MariaDB backup restores into a database named by its JDBC URL,"
                    + " such as jdbc:mysql://localhost:3306/sales, and '" + url + "' is not one");
        }
        if (dbUser == null) {
            throw new UsageException("Name the database account with --db-user; its password is read from "
                    + (dbPasswordVariable != null ? dbPasswordVariable : Secrets.DB_PASSWORD_VARIABLE)
                    + ", or asked for");
        }
        MySqlConfig config = MySqlConfig.fromJdbcUrl(url, dbUser, secrets.databasePassword(dbPasswordVariable, dbUser));
        String database = config.getDatabase();
        if (database == null || database.isBlank()) {
            throw new UsageException("Name the database in the URL: jdbc:mysql://host:port/database");
        }
        // Read through a connection with no database selected: after a lost server the database
        // does not exist yet, and the restore creates it.
        int tables;
        try (Connection connection = config.openServerConnection();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = ?")) {
            query.setString(1, database);
            try (ResultSet rs = query.executeQuery()) {
                tables = rs.next() ? rs.getInt(1) : 0;
            }
        }
        return new RestoreTarget(new MySqlBackupSource(config), database,
                tables > 0 ? "the database " + database + " has " + tables + " table(s)" : null);
    }

    private static boolean nonEmptyFolder(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return false;
        }
        if (!Files.isDirectory(folder)) {
            throw new UsageException(folder + " is a file; this backup restores into a folder");
        }
        try (Stream<Path> children = Files.list(folder)) {
            return children.findAny().isPresent();
        }
    }
}
