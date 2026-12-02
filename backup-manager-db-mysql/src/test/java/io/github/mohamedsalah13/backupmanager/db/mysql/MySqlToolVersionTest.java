package io.github.mohamedsalah13.backupmanager.db.mysql;

import io.github.mohamedsalah13.backupmanager.db.mysql.MySqlToolVersion.Flavor;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Telling MySQL's tools from MariaDB's, and building a command line each of them accepts. */
class MySqlToolVersionTest {

    private static final String MYSQL_8 =
            "mysqldump  Ver 8.0.31 for Win64 on x86_64 (MySQL Community Server - GPL)";
    private static final String MYSQL_57 =
            "mysqldump  Ver 10.13 Distrib 5.7.44, for Linux (x86_64)";
    private static final String MYSQL_55 =
            "mysqldump  Ver 10.13 Distrib 5.5.62, for Linux (x86_64)";
    private static final String MARIADB_10 =
            "mysqldump  Ver 10.19 Distrib 10.11.6-MariaDB, for debian-linux-gnu (x86_64)";
    private static final String MARIADB_11 =
            "mariadb-dump from 11.4.2-MariaDB, client 10.19 for Linux (x86_64)";

    private static final Path OPTIONS = Path.of("backup.cnf");

    @Test
    void readsMySqlFromItsVersionLine() {
        assertThat(MySqlToolVersion.parse(MYSQL_8)).isEqualTo(new MySqlToolVersion(Flavor.MYSQL, 8, 0));
        assertThat(MySqlToolVersion.parse("mysqldump  Ver 8.4.3 for Linux on x86_64 (MySQL Community Server - GPL)"))
                .isEqualTo(new MySqlToolVersion(Flavor.MYSQL, 8, 4));
    }

    @Test
    void readsTheReleaseNotTheToolRevisionFromOlderMySql() {
        // "Ver 10.13" is mysqldump's own revision; the release is what follows "Distrib".
        assertThat(MySqlToolVersion.parse(MYSQL_57)).isEqualTo(new MySqlToolVersion(Flavor.MYSQL, 5, 7));
    }

    @Test
    void readsMariaDbUnderEitherToolName() {
        assertThat(MySqlToolVersion.parse(MARIADB_10)).isEqualTo(new MySqlToolVersion(Flavor.MARIADB, 10, 11));
        assertThat(MySqlToolVersion.parse(MARIADB_11)).isEqualTo(new MySqlToolVersion(Flavor.MARIADB, 11, 4));
        assertThat(MySqlToolVersion.parse(
                "mysql  Ver 15.1 Distrib 10.4.32-MariaDB, for Win64 (AMD64), source revision c4143f9")
                .describe()).isEqualTo("MariaDB 10.4");
    }

    @Test
    void anUnreadableVersionGetsNoOptionalFlags() {
        MySqlToolVersion tool = MySqlToolVersion.parse("something else entirely");

        assertThat(tool.flavor()).isEqualTo(Flavor.MYSQL);
        assertThat(tool.knowsSetGtidPurged()).isFalse();
        assertThat(tool.knowsColumnStatistics()).isFalse();
        assertThat(MySqlToolVersion.parse("")).isEqualTo(MySqlToolVersion.UNKNOWN);
        assertThat(MySqlToolVersion.parse(null)).isEqualTo(MySqlToolVersion.UNKNOWN);
    }

    @Test
    void mariaDbIsNeverHandedMySqlOnlyOptions() {
        for (String version : List.of(MARIADB_10, MARIADB_11)) {
            List<String> command = source(false).dumpCommand(MySqlToolVersion.parse(version), OPTIONS);

            assertThat(command).noneMatch(arg -> arg.startsWith("--set-gtid-purged"));
            assertThat(command).noneMatch(arg -> arg.startsWith("--column-statistics"));
            assertThat(command).contains("--single-transaction", "--hex-blob", "sales");
        }
    }

    @Test
    void mySqlGetsTheOptionsItsVersionHas() {
        assertThat(source(false).dumpCommand(MySqlToolVersion.parse(MYSQL_8), OPTIONS))
                .contains("--set-gtid-purged=OFF", "--column-statistics=0");
        assertThat(source(false).dumpCommand(MySqlToolVersion.parse(MYSQL_57), OPTIONS))
                .contains("--set-gtid-purged=OFF")
                .doesNotContain("--column-statistics=0");
        assertThat(source(false).dumpCommand(MySqlToolVersion.parse(MYSQL_55), OPTIONS))
                .doesNotContain("--set-gtid-purged=OFF", "--column-statistics=0");
    }

    @Test
    void theOptionsFileComesFirstWhicheverToolItIs() {
        for (String version : List.of(MYSQL_8, MARIADB_10)) {
            List<String> command = source(false).dumpCommand(MySqlToolVersion.parse(version), OPTIONS);

            assertThat(command.get(0)).isEqualTo("mysqldump");
            assertThat(command.get(1)).startsWith("--defaults-extra-file=");
        }
    }

    @Test
    void tlsIsRequestedInEachVendorsOwnWords() {
        assertThat(source(true).optionsFileContent(MySqlToolVersion.parse(MYSQL_8)))
                .contains("ssl-mode=REQUIRED");
        assertThat(source(true).optionsFileContent(MySqlToolVersion.parse(MARIADB_10)))
                .contains("ssl\n")
                .doesNotContain("ssl-mode");
        assertThat(source(false).optionsFileContent(MySqlToolVersion.parse(MARIADB_10)))
                .doesNotContain("ssl");
    }

    @Test
    void theToolsConnectOverTcpLikeTheJdbcDriver() {
        // Found by CI on Linux: there the tools take host "localhost" to mean the local socket
        // file and ignore the port, so they reached a different server from the JDBC one, or none.
        for (String version : List.of(MYSQL_8, MARIADB_10)) {
            assertThat(source(false).dumpCommand(MySqlToolVersion.parse(version), OPTIONS))
                    .contains("--host=localhost", "--port=3306", "--protocol=tcp");
        }
        assertThat(source(false).restoreCommand(OPTIONS, "sales_copy", false))
                .contains("--host=localhost", "--port=3306", "--protocol=tcp");
    }

    @Test
    void optionValuesAreQuotedSoACommentCharacterStaysPartOfThePassword() {
        // In an options file '#' starts a comment even mid-line, and '\' starts an escape.
        MySqlBackupSource source = new MySqlBackupSource(
                MySqlConfig.of("localhost", 3306, "sales", "app \"x\"", "p#ss \"q\" \\back w'rd\tend"));

        String content = source.optionsFileContent(MySqlToolVersion.parse(MYSQL_8));

        assertThat(content).contains("user=\"app \\\"x\\\"\"\n");
        assertThat(content).contains("password=\"p#ss \\\"q\\\" \\\\back w'rd\\tend\"\n");
    }

    @Test
    void theRestoreCommandHoldsNothingOnlyOneVendorKnows() {
        List<String> stopping = source(false).restoreCommand(OPTIONS, "sales_copy", false);
        List<String> continuing = source(false).restoreCommand(OPTIONS, "sales_copy", true);

        // MariaDB-only; MySQL's client refuses to start with it.
        assertThat(stopping).doesNotContain("--abort-source-on-error").doesNotContain("--force");
        assertThat(stopping).endsWith("sales_copy");
        assertThat(continuing).contains("--force");
    }

    private static MySqlBackupSource source(boolean ssl) {
        return new MySqlBackupSource(
                MySqlConfig.of("localhost", 3306, "sales", "app", "secret").setUseSsl(ssl));
    }
}
