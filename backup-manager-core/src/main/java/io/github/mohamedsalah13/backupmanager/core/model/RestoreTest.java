package io.github.mohamedsalah13.backupmanager.core.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * The outcome of testing that a backup restores: when, how, and whether it passed.
 *
 * <p>A backup is kept with the last test of it ({@link BackupRecord#getRestoreTest()}), so
 * "the backups work" is a fact with a date on it rather than an assumption.
 *
 * @param testedAt       when the test started
 * @param passed         whether the backup was read, decoded and, for {@link Method#SCRATCH},
 *                       restored without an error
 * @param method         how far the test went
 * @param durationMillis how long the test took
 * @param error          why it failed; null when it passed
 */
public record RestoreTest(Instant testedAt, boolean passed, Method method, long durationMillis, String error) {

    /** How far a restore test goes. */
    public enum Method {
        /**
         * Downloads the backup, checks its checksum, decrypts and decompresses it, and hands it
         * to the source to read through without writing anything. This proves the file is
         * intact and that the password still opens it. A source checks what it can without a
         * target: SQLite opens the database and runs its integrity check.
         */
        READ,
        /**
         * Restores the backup for real into a scratch target of the source's own, such as a
         * temporary database on the same server, then removes it. This also proves that the
         * server accepts what the backup holds. A source with no scratch target is tested with
         * {@link #READ} instead, and the result says so.
         */
        SCRATCH
    }

    public RestoreTest {
        Objects.requireNonNull(testedAt, "testedAt");
        Objects.requireNonNull(method, "method");
    }

    public static RestoreTest passed(Instant testedAt, Method method, Duration took) {
        return new RestoreTest(testedAt, true, method, took.toMillis(), null);
    }

    public static RestoreTest failed(Instant testedAt, Method method, Duration took, String error) {
        return new RestoreTest(testedAt, false, method, took.toMillis(), error);
    }

    public Duration duration() {
        return Duration.ofMillis(durationMillis);
    }
}
