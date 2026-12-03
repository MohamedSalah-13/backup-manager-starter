package io.github.mohamedsalah13.backupmanager.db.mysql;

import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Finds a real MySQL or MariaDB server for the integration tests, or skips them.
 *
 * <p>A server you already run wins: pass {@code -Dbackup.test.mysql=host:port} (or the
 * environment variable {@code BACKUP_TEST_MYSQL}), with {@code backup.test.mysql.user} and
 * {@code backup.test.mysql.password} when they are not {@code root} and empty. The account must
 * be allowed to create and drop databases; every test works in a database of its own, named
 * {@code bm_test_...}, and drops it afterwards. {@code backup.test.mariadb} does the same for
 * the MariaDB tests.
 *
 * <p>Otherwise a container is started when Docker is running Linux containers. With neither,
 * the tests are skipped rather than failed: that is the case on a GitHub Actions Windows runner,
 * whose Docker only runs Windows containers.
 *
 * <p>Public, and in this module's test jar, so the command-line tool's tests use the same server.
 */
public final class MySqlTestServer {

    private static final String MYSQL_IMAGE = "mysql:8.4";
    private static final String MARIADB_IMAGE = "mariadb:11.4";

    /** One lookup per vendor for the whole run; a null value means "looked, found nothing". */
    private static final Map<String, Server> FOUND = new HashMap<>();

    private MySqlTestServer() {
    }

    public static Server require() {
        return require("backup.test.mysql", "MySQL",
                () -> new MySQLContainer(MYSQL_IMAGE).withUsername("root"));
    }

    public static Server requireMariaDb() {
        return require("backup.test.mariadb", "MariaDB",
                () -> new MariaDBContainer(MARIADB_IMAGE).withUsername("root"));
    }

    private static synchronized Server require(String key, String vendor,
                                               Supplier<JdbcDatabaseContainer<?>> container) {
        if (!FOUND.containsKey(key)) {
            FOUND.put(key, find(key, container));
        }
        Server server = FOUND.get(key);
        Assumptions.assumeTrue(server != null,
                "No " + vendor + " server to test against: start Docker with Linux containers, or pass -D"
                        + key + "=host:port");
        return server;
    }

    private static Server find(String key, Supplier<JdbcDatabaseContainer<?>> container) {
        String address = setting(key);
        if (address != null) {
            int colon = address.lastIndexOf(':');
            String host = colon < 0 ? address : address.substring(0, colon);
            int port = colon < 0 ? 3306 : Integer.parseInt(address.substring(colon + 1));
            String user = setting(key + ".user");
            String password = setting(key + ".password");
            return new Server(host, port, user != null ? user : "root", password != null ? password : "");
        }
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            return null;
        }
        String osType = DockerClientFactory.instance().getInfo().getOsType();
        if (osType != null && !"linux".equalsIgnoreCase(osType)) {
            // The MySQL and MariaDB images are Linux images.
            return null;
        }
        // Never stopped by hand: Testcontainers removes it when the JVM exits.
        JdbcDatabaseContainer<?> started = container.get();
        started.start();
        return new Server(started.getHost(), started.getMappedPort(3306), "root", started.getPassword());
    }

    private static String setting(String key) {
        String value = System.getProperty(key);
        if (value == null) {
            value = System.getenv(key.toUpperCase(Locale.ROOT).replace('.', '_'));
        }
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record Server(String host, int port, String user, String password) {

        public MySqlConfig config(String database) {
            return MySqlConfig.of(host, port, database, user, password);
        }

        public Connection connect(String database) throws SQLException {
            return DriverManager.getConnection(
                    "jdbc:mysql://" + host + ":" + port + "/" + database
                            + "?useSSL=false&allowPublicKeyRetrieval=true",
                    user, password);
        }

        /** Creates an empty database with a name no other test or run will pick. */
        public String createDatabase() throws SQLException {
            String name = "bm_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4");
            return name;
        }

        public void dropDatabase(String name) throws SQLException {
            if (name != null) {
                execute("DROP DATABASE IF EXISTS `" + name + "`");
            }
        }

        private void execute(String sql) throws SQLException {
            try (Connection connection = connect("");
                 Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
        }
    }
}
