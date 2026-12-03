package io.github.mohamedsalah13.backupmanager.spring.notify;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code backup.notifications.*}: who is told when backups go wrong, and how. Needs the
 * optional module {@code backup-manager-notify}.
 *
 * <pre>{@code
 * backup:
 *   notifications:
 *     stale-after: 26h
 *     telegram:
 *       bot-token: ${TELEGRAM_BOT_TOKEN}
 *       chat-id: "123456789"
 * }</pre>
 *
 * <p>Nothing is sent until at least one channel is configured. Keep tokens and passwords in
 * environment variables, as above, never in the file itself.
 *
 * <p>This class names no type from the optional module, so binding it never needs the module.
 */
@ConfigurationProperties(prefix = "backup.notifications")
public class BackupNotificationProperties {

    /** Turns notifications off without removing their configuration. */
    private boolean enabled = true;

    /** Which events to send: failed, partial, recovered, stale. Empty means all four. */
    private List<String> events = new ArrayList<>();

    /** How long any enabled job may go without a successful backup before it is reported. Off unless set. */
    private Duration staleAfter;

    /** How often staleness is checked. */
    private Duration staleCheckInterval = Duration.ofMinutes(15);

    /** The language of the messages, such as {@code ar} or {@code en}; the machine's by default. */
    private String locale;

    /** The time zone the dates are shown in, such as {@code Africa/Cairo}; the machine's by default. */
    private String zone;

    /** Names the machine or site in every message; its host name by default. */
    private String origin;

    /** Settings for single jobs, by job name. */
    private final Map<String, JobNotificationProperties> jobs = new LinkedHashMap<>();

    private final Webhook webhook = new Webhook();
    private final Telegram telegram = new Telegram();
    private final Email email = new Email();

    /** True when at least one channel has what it needs to be built. */
    public boolean hasChannel() {
        return webhook.isConfigured() || telegram.isConfigured() || email.isConfigured();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getEvents() {
        return events;
    }

    public void setEvents(List<String> events) {
        this.events = events == null ? new ArrayList<>() : new ArrayList<>(events);
    }

    public Duration getStaleAfter() {
        return staleAfter;
    }

    public void setStaleAfter(Duration staleAfter) {
        this.staleAfter = staleAfter;
    }

    public Duration getStaleCheckInterval() {
        return staleCheckInterval;
    }

    public void setStaleCheckInterval(Duration staleCheckInterval) {
        this.staleCheckInterval = staleCheckInterval;
    }

    public String getLocale() {
        return locale;
    }

    public void setLocale(String locale) {
        this.locale = locale;
    }

    public String getZone() {
        return zone;
    }

    public void setZone(String zone) {
        this.zone = zone;
    }

    public String getOrigin() {
        return origin;
    }

    public void setOrigin(String origin) {
        this.origin = origin;
    }

    public Map<String, JobNotificationProperties> getJobs() {
        return jobs;
    }

    public Webhook getWebhook() {
        return webhook;
    }

    public Telegram getTelegram() {
        return telegram;
    }

    public Email getEmail() {
        return email;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    /** {@code backup.notifications.jobs.<name>.*}. */
    public static class JobNotificationProperties {

        /** The limit for this job in place of the general one; {@code 0} leaves the job out. */
        private Duration staleAfter;

        public Duration getStaleAfter() {
            return staleAfter;
        }

        public void setStaleAfter(Duration staleAfter) {
            this.staleAfter = staleAfter;
        }
    }

    /** Posts JSON to a URL. */
    public static class Webhook {

        /** Where to post. A URL with a token in it is a secret: read it from the environment. */
        private String url;

        /** Headers sent with every request, such as {@code Authorization}. */
        private final Map<String, String> headers = new LinkedHashMap<>();

        /**
         * Sends only this field with the message, for a chat service: {@code text} for Slack,
         * Mattermost or Google Chat, {@code content} for Discord. Unset sends every fact.
         */
        private String textField;

        private Duration timeout = Duration.ofSeconds(30);

        boolean isConfigured() {
            return present(url);
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public Map<String, String> getHeaders() {
            return headers;
        }

        public String getTextField() {
            return textField;
        }

        public void setTextField(String textField) {
            this.textField = textField;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }

    /** A Telegram bot that writes to a chat. */
    public static class Telegram {

        /** The bot's token from BotFather. Read it from the environment. */
        private String botToken;

        /** The chat to write to: a number, or {@code @name} for a public channel. */
        private String chatId;

        boolean isConfigured() {
            return present(botToken) || present(chatId);
        }

        public String getBotToken() {
            return botToken;
        }

        public void setBotToken(String botToken) {
            this.botToken = botToken;
        }

        public String getChatId() {
            return chatId;
        }

        public void setChatId(String chatId) {
            this.chatId = chatId;
        }
    }

    /** Plain-text mail through an SMTP server. */
    public static class Email {

        private String host;

        /** The port; by default the one the security calls for: 587, 465 or 25. */
        private int port;

        /** {@code starttls} (the default), {@code ssl}, or {@code none} for a local relay. */
        private String security = "starttls";

        private String username;

        /** Read it from the environment. */
        private String password;

        private String from;

        /** The sender's name as a mail client shows it. */
        private String fromName;

        private List<String> to = new ArrayList<>();

        private Duration timeout = Duration.ofSeconds(30);

        boolean isConfigured() {
            return present(host);
        }

        public String getHost() {
            return host;
        }

        public void setHost(String host) {
            this.host = host;
        }

        public int getPort() {
            return port;
        }

        public void setPort(int port) {
            this.port = port;
        }

        public String getSecurity() {
            return security;
        }

        public void setSecurity(String security) {
            this.security = security;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getFrom() {
            return from;
        }

        public void setFrom(String from) {
            this.from = from;
        }

        public String getFromName() {
            return fromName;
        }

        public void setFromName(String fromName) {
            this.fromName = fromName;
        }

        public List<String> getTo() {
            return to;
        }

        public void setTo(List<String> to) {
            this.to = to == null ? new ArrayList<>() : new ArrayList<>(to);
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }
    }
}
