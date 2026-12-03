package io.github.mohamedsalah13.backupmanager.notify;

/** What a notification is about. */
public enum NotificationEvent {

    /** A backup failed: nothing usable was stored, or it stopped at its timeout. */
    FAILED,

    /** A backup was stored on some of its destinations, not all of them. */
    PARTIAL,

    /** A backup succeeded after the job's previous run had failed or been only partly stored. */
    RECOVERED,

    /**
     * A job has had no successful backup for longer than it is allowed. Found by a check the
     * notifier runs on its own, because a job that never runs fires no event at all.
     */
    STALE,

    /**
     * A backup did not restore when it was tested, by the job's restore-test schedule or on
     * request: it may be damaged, or no longer opens with the job's password.
     */
    RESTORE_TEST_FAILED,

    /** Sent by {@link BackupNotifier#sendTest()}, to see that a channel delivers. */
    TEST
}
