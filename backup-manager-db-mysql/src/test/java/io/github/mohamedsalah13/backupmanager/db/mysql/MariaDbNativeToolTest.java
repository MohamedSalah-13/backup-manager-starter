package io.github.mohamedsalah13.backupmanager.db.mysql;

/**
 * The installed {@code mysqldump} and client against a MariaDB server.
 *
 * <p>Where the installed tools are MySQL 8's this is the mixed case that used to fail:
 * {@code mysqldump} asks a MariaDB server for {@code information_schema.COLUMN_STATISTICS},
 * which it does not have.
 */
class MariaDbNativeToolTest extends MySqlNativeToolTest {

    @Override
    MySqlTestServer.Server findServer() {
        return MySqlTestServer.requireMariaDb();
    }
}
