package io.github.mohamedsalah13.backupmanager.db.mysql;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which command-line tools are installed, read from what they print for {@code --version}.
 *
 * <p>MySQL and MariaDB ship tools with the same names ({@code mysqldump}, {@code mysql}) that
 * no longer accept the same options. An option one of them does not know is not ignored: the
 * tool refuses to start. So the command line has to be built for the tool that is actually
 * there.
 *
 * @param major zero when the version could not be read
 */
record MySqlToolVersion(Flavor flavor, int major, int minor) {

    enum Flavor {
        MYSQL, MARIADB
    }

    /** A tool that printed nothing recognisable: treated as MySQL, with no optional flags. */
    static final MySqlToolVersion UNKNOWN = new MySqlToolVersion(Flavor.MYSQL, 0, 0);

    // "mysqldump  Ver 10.13 Distrib 5.7.44, for Linux (x86_64)"
    // "mysqldump  Ver 10.19 Distrib 10.11.6-MariaDB, for debian-linux-gnu (x86_64)"
    private static final Pattern DISTRIB = Pattern.compile("Distrib (\\d+)\\.(\\d+)");
    // "mariadb-dump from 11.4.2-MariaDB, client 10.19 for Linux (x86_64)"
    private static final Pattern FROM = Pattern.compile("from (\\d+)\\.(\\d+)");
    // "mysqldump  Ver 8.0.31 for Win64 on x86_64 (MySQL Community Server - GPL)"
    private static final Pattern VER = Pattern.compile("Ver (\\d+)\\.(\\d+)");

    static MySqlToolVersion parse(String versionOutput) {
        if (versionOutput == null || versionOutput.isBlank()) {
            return UNKNOWN;
        }
        Flavor flavor = versionOutput.toLowerCase(Locale.ROOT).contains("mariadb")
                ? Flavor.MARIADB : Flavor.MYSQL;
        // "Ver" comes last: where "Distrib" is present, "Ver" is the tool's own revision
        // number (10.13, 15.1), not the release it belongs to.
        for (Pattern pattern : new Pattern[]{DISTRIB, FROM, VER}) {
            Matcher m = pattern.matcher(versionOutput);
            if (m.find()) {
                return new MySqlToolVersion(flavor, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
            }
        }
        return new MySqlToolVersion(flavor, 0, 0);
    }

    boolean isMariaDb() {
        return flavor == Flavor.MARIADB;
    }

    private boolean atLeast(int wantedMajor, int wantedMinor) {
        return major > wantedMajor || major == wantedMajor && minor >= wantedMinor;
    }

    /** {@code --set-gtid-purged} arrived in MySQL 5.6. MariaDB's tool has never had it. */
    boolean knowsSetGtidPurged() {
        return flavor == Flavor.MYSQL && atLeast(5, 6);
    }

    /** {@code --column-statistics} arrived in MySQL 8.0. MariaDB's tool has never had it. */
    boolean knowsColumnStatistics() {
        return flavor == Flavor.MYSQL && atLeast(8, 0);
    }

    /** For log lines and the backup record, e.g. {@code "MariaDB 10.11"}. */
    String describe() {
        String name = flavor == Flavor.MARIADB ? "MariaDB" : "MySQL";
        return major == 0 ? name : name + " " + major + "." + minor;
    }
}
