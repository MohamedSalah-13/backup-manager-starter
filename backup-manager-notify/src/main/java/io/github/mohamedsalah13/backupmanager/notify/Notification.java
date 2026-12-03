package io.github.mohamedsalah13.backupmanager.notify;

import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;

import java.time.Instant;
import java.util.Objects;

/**
 * One message for the channels: what happened, worded in the notifier's language, and the
 * facts it was worded from, for a channel that sends data rather than text.
 *
 * @param event       what happened
 * @param jobName     the job it concerns; null for {@link NotificationEvent#TEST}
 * @param record      the run, for {@link NotificationEvent#FAILED}, {@link NotificationEvent#PARTIAL}
 *                    and {@link NotificationEvent#RECOVERED}; a copy, so a channel may keep it
 * @param lastSuccess for {@link NotificationEvent#STALE}, when the job's last successful backup
 *                    started; null when it has none
 * @param occurredAt  when the notifier saw it happen
 * @param origin      the machine or site that sends it, so one inbox can serve several
 * @param subject     one line, for a mail subject or a chat message's first line
 * @param text        the message itself
 */
public record Notification(
        NotificationEvent event,
        String jobName,
        BackupRecord record,
        Instant lastSuccess,
        Instant occurredAt,
        String origin,
        String subject,
        String text) {

    public Notification {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(text, "text");
    }
}
