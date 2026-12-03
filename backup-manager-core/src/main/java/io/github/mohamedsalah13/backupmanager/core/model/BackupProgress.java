package io.github.mohamedsalah13.backupmanager.core.model;

/**
 * Immutable progress snapshot emitted while a run is in flight.
 *
 * <p>{@code totalBytes} is frequently unknown — a {@code mysqldump} stream has no
 * declared length — so {@link #fraction()} returns a negative value to mean
 * "indeterminate" rather than pretending to know.
 *
 * <p>{@code detail} is the step in English. Every update the library's own modules emit also
 * carries it as a {@code message}, a {@link ProgressStep} with its arguments, which a user
 * interface can word in its own language. An update from a source or destination outside the
 * library may have no message; show its {@code detail} then.
 */
public record BackupProgress(
        String jobName,
        BackupPhase phase,
        String detail,
        long processedBytes,
        long totalBytes,
        ProgressMessage message) {

    public static final double INDETERMINATE = -1d;

    /** An update with no {@link ProgressMessage}, only English text. */
    public BackupProgress(String jobName, BackupPhase phase, String detail,
                          long processedBytes, long totalBytes) {
        this(jobName, phase, detail, processedBytes, totalBytes, null);
    }

    public static BackupProgress of(String jobName, BackupPhase phase, String detail) {
        return new BackupProgress(jobName, phase, detail, 0L, -1L);
    }

    public static BackupProgress of(String jobName, BackupPhase phase, String detail,
                                    long processedBytes, long totalBytes) {
        return new BackupProgress(jobName, phase, detail, processedBytes, totalBytes);
    }

    /** An update whose {@code detail} is the message in English. */
    public static BackupProgress of(String jobName, BackupPhase phase, ProgressMessage message) {
        return of(jobName, phase, message, 0L, -1L);
    }

    /** An update whose {@code detail} is the message in English. */
    public static BackupProgress of(String jobName, BackupPhase phase, ProgressMessage message,
                                    long processedBytes, long totalBytes) {
        return new BackupProgress(jobName, phase, message != null ? message.toEnglish() : null,
                processedBytes, totalBytes, message);
    }

    /** Completion in {@code [0,1]}, or {@link #INDETERMINATE} when the total is unknown. */
    public double fraction() {
        if (totalBytes <= 0) {
            return INDETERMINATE;
        }
        return Math.min(1d, (double) processedBytes / (double) totalBytes);
    }

    public boolean isIndeterminate() {
        return totalBytes <= 0;
    }
}
