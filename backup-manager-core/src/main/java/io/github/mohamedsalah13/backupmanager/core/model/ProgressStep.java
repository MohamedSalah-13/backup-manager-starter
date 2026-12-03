package io.github.mohamedsalah13.backupmanager.core.model;

/**
 * Each step the library's own modules report while a run is in flight, with its wording in
 * English.
 *
 * <p>A {@link BackupProgress} carries the step and its arguments as a {@link ProgressMessage},
 * beside the English text in {@link BackupProgress#detail()}, so a user interface can word it in
 * its own language: the JavaFX module looks up {@code progress.<NAME>} in its message bundle.
 * The English pattern is a {@link java.text.MessageFormat} pattern; an argument is a
 * {@link ProgressMessage.Size} where it is a number of bytes, so it can be formatted for the
 * reader's locale too.
 *
 * <p>A source or destination outside this library has no step of its own here: it reports plain
 * text, which a user interface shows as it is.
 */
public enum ProgressStep {

    // ---------------------------------------------------------------- backup
    VALIDATING("Validating source and destinations"),
    /** The attempt, then how many there are. */
    RETRYING_DUMP("Retrying the dump (attempt {0} of {1})"),
    /** What the source describes itself as. */
    READING_SOURCE("Reading {0}"),
    /** The bytes read so far. */
    READ("Read {0}"),
    /** The destination's name. */
    STORING("Storing on {0}"),
    /** The destination's name, the round, then how many there are. */
    STORING_AGAIN("Storing on {0} (attempt {1} of {2})"),
    VERIFYING_COPIES("Verifying stored copies"),
    APPLYING_RETENTION("Applying retention policy"),
    BACKUP_COMPLETE("Backup complete"),
    BACKUP_FAILED("Backup failed"),
    /** Why the run failed, as the error said it. */
    FAILURE("{0}"),

    // --------------------------------------------------------------- restore
    /** Which backup of the chain, how many there are, then its file name. */
    RESTORING_LINK("Restoring {0} of {1}: {2}"),
    /** The file name, then the destination's name. */
    FETCHING("Fetching {0} from {1}"),
    /** The file name. */
    VERIFYING_FILE("Verifying {0}"),
    RESTORE_COMPLETE("Restore complete"),
    /** The scratch target: a database name, or a file. */
    RESTORING_TO_SCRATCH("Restoring into {0} to test it"),
    RESTORE_TEST_PASSED("The restore test passed"),

    // -------------------------------------------------------- files and folders
    /** How many files so far. */
    ARCHIVED_FILES("Archived {0} files"),
    /** How many files so far. */
    RESTORED_FILES("Restored {0} files"),

    // ------------------------------------------------------- file databases
    SQLITE_SNAPSHOT("Creating a consistent SQLite snapshot"),
    /** The size of the snapshot. */
    SNAPSHOT_SIZE("Snapshot of {0}"),
    H2_EXPORT("Exporting H2 database"),
    DERBY_BACKUP("Running the Derby online backup"),
    DERBY_PACKING("Packing the Derby backup"),

    // ------------------------------------------------------------ MySQL
    MYSQLDUMP("Running mysqldump"),
    JDBC_EXPORT("Exporting over JDBC"),
    /** The bytes written so far. */
    DUMPED("Dumped {0}"),
    /** The table, which one it is, then how many there are. */
    EXPORTING_TABLE("Exporting table {0} ({1} of {2})"),
    MYSQL_CLIENT_RESTORE("Restoring with the mysql client"),
    JDBC_RESTORE("Restoring over JDBC"),
    /** How many statements so far. */
    EXECUTED_STATEMENTS("Executed {0} statements"),

    // ---------------------------------------------------------- destinations
    /** The destination's name. */
    COPYING_TO("Copying to {0}"),
    /** The destination or service. */
    UPLOADING_TO("Uploading to {0}"),
    /** The part number, then the service. */
    UPLOADING_PART("Uploading part {0} to {1}"),
    /** The destination or service. */
    UPLOADED_TO("Uploaded to {0}"),
    /** The destination or service. */
    DOWNLOADING_FROM("Downloading from {0}"),
    /** The destination or service. */
    DOWNLOADED_FROM("Downloaded from {0}");

    private final String english;

    ProgressStep(String english) {
        this.english = english;
    }

    /** The English {@link java.text.MessageFormat} pattern. */
    public String getEnglishPattern() {
        return english;
    }

    /** This step with its arguments, in the order the pattern numbers them. */
    public ProgressMessage with(Object... args) {
        return new ProgressMessage(this, args);
    }
}
