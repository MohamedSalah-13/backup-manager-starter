package io.github.mohamedsalah13.backupmanager.cli;

/** The command was given wrongly: the tool says how, and exits with {@link BackupCli#USAGE}. */
final class UsageException extends RuntimeException {

    UsageException(String message) {
        super(message);
    }
}
