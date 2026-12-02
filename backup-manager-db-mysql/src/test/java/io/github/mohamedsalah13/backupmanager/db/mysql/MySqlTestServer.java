package io.github.mohamedsalah13.backupmanager.db.mysql;

import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.mysql.MySQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.UUID;

/**
 * Finds a real MySQL server for the integration tests, or skips them.
 *
 * <p>A server you already run wins: pass {@code -Dbackup.test.mysql=host:port} (or the
 * environment variable {@code BACKUP_TEST_MYSQL}), with {@code backup.test.mysql.user} and
 * {@code backup.test.mysql.password} when they are not {@code root} and empty. The account must
 * be allowed to create and drop databases; every test works in a database of its own, named
 * {@code bm_test_...}, and drops it afterwards.
 *
 * <p>Otherwise a MySQL container is started when Docker is running. With neither, the tests
 * are skipped rather than failed.
 */
final class MySqlTestServer {

    private static final String IMAGE = "mysql:8.4";

    private static Server server;
    private static boolean looked;

    private MySqlTestServer() {
    }

    static synchronized Server require() {
        if (!looked) {
            looked = true;
            server = find();
        }
        Assumptions.assumeTrue(server != null,
                "No MySQL server to test against: start Docker, or pass -Dbackup.test.mysql=host:port");
        return server;
    }

    private static Server find() {
        String address = setting("backup.test.mysql");
        if (address != null) {
            int colon = address.lastIndexOf(':');
            String host = colon < 0 ? address : address.substring(0, colon);
            int port = colon < 0 ? 3306 : Integer.parseInt(address.substring(colon + 1));
            String user = setting("backup.test.mysql.user");
            String password = setting("backup.test.mysql.password");
            return new Server(host, port, user != null ? user : "root", password != null ? password : "");
        }
        if (!DockerClientFactory.instance().isDockerAvailable()) {
            return null;
        }
        // Never stopped by hand: Testcontainers removes it when the JVM exits.
        MySQLContainer container = new MySQLContainer(IMAGE).withUsername("root");
        container.start();
        return new Server(container.getHost(), container.getMappedPort(3306), "root", container.getPassword());
    }

    private static String setting(String key) {
        String value = System.getProperty(key);
        if (value == null) {
            value = System.getenv(key.toUpperCase(Locale.ROOT).replace('.', '_'));
        }
        return value == null || value.isBlank() ? null : value.trim();
    }

    record Server(String host, int port, String user, String password) {

        MySqlConfig config(String database) {
            return MySqlConfig.of(host, port, database, user, password);
        }

        Connection connect(String database) throws SQLException {
            return DriverManager.getConnection(
                    "jdbc:mysql://" + host + ":" + port + "/" + database
                            + "?useSSL=false&allowPublicKeyRetrieval=true",
                    user, password);
        }

        /** Creates an empty database with a name no other test or run will pick. */
        String createDatabase() throws SQLException {
            String name = "bm_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            execute("CREATE DATABASE `" + name + "` CHARACTER SET utf8mb4");
            return name;
        }

        void dropDatabase(String name) throws SQLException {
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
