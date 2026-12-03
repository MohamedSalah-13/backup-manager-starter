package io.github.mohamedsalah13.backupmanager.db.mysql;

/** The same round trip against a MariaDB server. */
class MariaDbRoundTripTest extends MySqlRoundTripTest {

    @Override
    MySqlTestServer.Server findServer() {
        return MySqlTestServer.requireMariaDb();
    }
}
