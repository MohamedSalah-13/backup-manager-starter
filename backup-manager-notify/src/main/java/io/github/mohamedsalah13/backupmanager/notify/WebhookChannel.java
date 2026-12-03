package io.github.mohamedsalah13.backupmanager.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Posts each notification as JSON to a URL.
 *
 * <p>By default the body carries every fact: the event, the job, the machine, the subject and
 * text, and the run itself.
 *
 * <pre>{@code
 * {"event":"FAILED","job":"erp","origin":"shop-1","occurredAt":"2026-12-03T02:31:07Z",
 *  "subject":"Backup failed: erp","text":"...",
 *  "record":{"id":"...","status":"FAILED","type":"FULL","startedAt":"...","finishedAt":"...",
 *            "fileName":null,"storedSize":0,"error":"Access denied for user 'backup'","locations":[]}}
 * }</pre>
 *
 * <p>A chat service that takes text in one field of its own, and refuses fields it does not
 * know, gets only that field: {@code textField("text")} for Slack, Mattermost or Google Chat,
 * {@code textField("content")} for Discord.
 *
 * <p>A webhook URL is often a secret in itself, so neither the logs nor an error name more of
 * it than its scheme and host.
 */
public final class WebhookChannel implements NotificationChannel {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final URI url;
    private final Map<String, String> headers;
    private final String textField;
    private final Duration timeout;
    private final String name;
    private final HttpClient http;

    /** A webhook that receives the full JSON body. */
    public WebhookChannel(URI url) {
        this(builder(url));
    }

    private WebhookChannel(Builder b) {
        this.url = b.url;
        this.headers = Map.copyOf(b.headers);
        this.textField = b.textField;
        this.timeout = b.timeout;
        this.name = b.name;
        this.http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public static Builder builder(URI url) {
        return new Builder(url);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void send(Notification notification) throws IOException {
        HttpRequest.Builder request = HttpRequest.newBuilder(url)
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body(notification)));
        headers.forEach(request::header);
        HttpResponse<String> response;
        try {
            response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while posting to the webhook at " + where());
        } catch (IOException e) {
            throw new IOException("Could not post to the webhook at " + where() + ": " + hide(e.toString()), null);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("The webhook at " + where() + " answered HTTP " + status);
        }
    }

    byte[] body(Notification n) throws IOException {
        ObjectNode body = JSON.createObjectNode();
        if (textField != null) {
            body.put(textField, n.subject() + "\n\n" + n.text());
            return JSON.writeValueAsBytes(body);
        }
        body.put("event", n.event().name());
        body.put("job", n.jobName());
        body.put("origin", n.origin());
        body.put("occurredAt", n.occurredAt().toString());
        body.put("subject", n.subject());
        body.put("text", n.text());
        if (n.event() == NotificationEvent.STALE) {
            body.put("lastSuccess", text(n.lastSuccess()));
        }
        if (n.record() != null) {
            body.set("record", record(n.record()));
        }
        return JSON.writeValueAsBytes(body);
    }

    private static ObjectNode record(BackupRecord r) {
        ObjectNode node = JSON.createObjectNode();
        node.put("id", r.getId());
        node.put("status", r.getStatus().name());
        node.put("type", r.getType().name());
        node.put("startedAt", text(r.getStartedAt()));
        node.put("finishedAt", text(r.getFinishedAt()));
        node.put("fileName", r.getFileName());
        node.put("storedSize", r.getStoredSize());
        node.put("error", r.getErrorMessage());
        ArrayNode locations = node.putArray("locations");
        for (StoredLocation location : r.getLocations()) {
            locations.addObject()
                    .put("destination", location.getProviderName())
                    .put("path", location.getPath())
                    .put("available", location.isAvailable())
                    .put("failure", location.getFailureMessage());
        }
        RestoreTest test = r.getRestoreTest();
        if (test != null) {
            node.putObject("restoreTest")
                    .put("testedAt", test.testedAt().toString())
                    .put("passed", test.passed())
                    .put("method", test.method().name())
                    .put("durationMillis", test.durationMillis())
                    .put("error", test.error());
        }
        return node;
    }

    private static String text(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    /** The URL as far as it is safe to show: its scheme and host. */
    private String where() {
        return url.getScheme() + "://" + url.getHost() + (url.getPort() > 0 ? ":" + url.getPort() : "");
    }

    private String hide(String message) {
        return message.replace(url.toString(), where() + "/…");
    }

    @Override
    public String toString() {
        return "WebhookChannel[" + where() + "]";
    }

    public static final class Builder {

        private final URI url;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private String textField;
        private Duration timeout = Duration.ofSeconds(30);
        private String name = "webhook";

        private Builder(URI url) {
            Objects.requireNonNull(url, "url");
            String scheme = url.getScheme();
            if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme) || url.getHost() == null) {
                throw new IllegalArgumentException("A webhook needs an http or https URL with a host");
            }
            this.url = url;
        }

        /** A header sent with every request, such as {@code Authorization}. */
        public Builder header(String name, String value) {
            headers.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
            return this;
        }

        public Builder headers(Map<String, String> values) {
            values.forEach(this::header);
            return this;
        }

        /**
         * Sends only {@code {"<field>": "<subject>\n\n<text>"}}, for a chat service that takes
         * its message in that field.
         */
        public Builder textField(String field) {
            this.textField = field == null || field.isBlank() ? null : field;
            return this;
        }

        /** How long to wait for the connection, and then for the answer. 30 seconds by default. */
        public Builder timeout(Duration timeout) {
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("The timeout must be positive");
            }
            this.timeout = timeout;
            return this;
        }

        /** The name the logs use; {@code webhook} by default. */
        public Builder name(String name) {
            this.name = Objects.requireNonNull(name, "name");
            return this;
        }

        public WebhookChannel build() {
            return new WebhookChannel(this);
        }
    }
}
