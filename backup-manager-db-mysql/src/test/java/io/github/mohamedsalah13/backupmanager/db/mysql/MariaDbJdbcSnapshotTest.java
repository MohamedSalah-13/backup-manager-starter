package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import org.junit.jupiter.api.Test;

import java.sql.Connection;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every JDBC dump test again, against a MariaDB server, plus the one thing that only exists
 * there: MariaDB's own JDBC driver.
 */
class MariaDbJdbcSnapshotTest extends MySqlJdbcSnapshotTest {

    @Override
    MySqlTestServer.Server findServer() {
        return MySqlTestServer.requireMariaDb();
    }

    @Test
    void dumpsAndRestoresThroughMariaDbsOwnDriver() throws Exception {
        try (Connection connection = server.connect(database)) {
            seedInvoices(connection, 5);
        }
        // A jdbc:mariadb URL is answered by MariaDB Connector/J, not by MySQL's driver.
        MySqlConfig config = MySqlConfig.fromJdbcUrl(
                "jdbc:mariadb://" + server.host() + ":" + server.port() + "/" + database,
                server.user(), server.password());

        BackupRecord record = backUp(config, ProgressCallback.NOOP);

        assertThat(record.getAttributes())
                .containsEntry("tableCount", "2")
                .containsEntry("consistentSnapshot", "true");
        assertThat(record.getAttributes().get("serverVersion")).containsIgnoringCase("MariaDB");

        restoreInto(restored, record);
        assertThat(count(restored, "invoices")).isEqualTo(5);
        assertThat(count(restored, "invoice_lines")).isEqualTo(15);
        assertThat(brokenInvoices(restored)).isZero();
    }
}
