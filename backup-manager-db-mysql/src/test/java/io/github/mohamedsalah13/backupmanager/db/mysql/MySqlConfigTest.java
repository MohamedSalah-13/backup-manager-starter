package io.github.mohamedsalah13.backupmanager.db.mysql;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The server connection a restore uses must not name the database the backup came from. */
class MySqlConfigTest {

    @Test
    void theServerUrlLeavesTheDatabaseOut() {
        assertThat(MySqlConfig.of("db.example", 3307, "shop", "app", "secret").serverJdbcUrl())
                .isEqualTo("jdbc:mysql://db.example:3307/");
    }

    @Test
    void aGivenUrlKeepsItsSchemeAndParameters() {
        assertThat(MySqlConfig.fromJdbcUrl("jdbc:mariadb://db.example:3307/shop?useSSL=true&connectTimeout=5000",
                "app", "secret").serverJdbcUrl())
                .isEqualTo("jdbc:mariadb://db.example:3307/?useSSL=true&connectTimeout=5000");
        assertThat(MySqlConfig.fromJdbcUrl("jdbc:mysql://db.example/shop", "app", "secret").serverJdbcUrl())
                .isEqualTo("jdbc:mysql://db.example/");
    }
}
