package io.github.mohamedsalah13.backupmanager.notify;

import java.io.IOException;

/**
 * Somewhere a notification can be sent: a webhook, a Telegram chat, a mailbox, or one of the
 * application's own.
 *
 * <p>{@link BackupNotifier} calls it on a thread of its own, never on the thread that ran the
 * backup, and one notification at a time. A send that throws is logged and tried once more
 * later; it never affects a backup.
 */
public interface NotificationChannel {

    /** A short name for the logs, such as {@code telegram}. It must not hold a secret. */
    String name();

    /**
     * Delivers the notification, or throws.
     *
     * @throws IOException when the channel could not deliver it. The message is logged, so it
     *                     must not hold a secret either: no token, password or full webhook URL.
     */
    void send(Notification notification) throws IOException;
}
