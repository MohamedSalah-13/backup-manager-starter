package io.github.mohamedsalah13.backupmanager.notify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/**
 * Sends each notification as a message from a Telegram bot to a chat.
 *
 * <p>Create the bot with BotFather, which gives its token, send it a message from the chat
 * that should receive the notifications, and read the chat's id from
 * {@code https://api.telegram.org/bot<token>/getUpdates}. Keep the token out of the source:
 *
 * <pre>{@code
 * new TelegramChannel(System.getenv("TELEGRAM_BOT_TOKEN"), "123456789")
 * }</pre>
 *
 * <p>The message is plain text, so nothing in a job name or an error has to be escaped. The
 * token is part of every request's URL; neither the logs nor an error show it.
 */
public final class TelegramChannel implements NotificationChannel {

    /** Telegram refuses a longer message. */
    static final int MAX_LENGTH = 4096;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final URI API = URI.create("https://api.telegram.org");

    private final String token;
    private final String chatId;
    private final URI sendMessage;
    private final Duration timeout;
    private final HttpClient http;

    public TelegramChannel(String botToken, String chatId) {
        this(botToken, chatId, API, Duration.ofSeconds(30));
    }

    /** As {@link #TelegramChannel(String, String)}, through another API server, such as a local Bot API server. */
    public TelegramChannel(String botToken, String chatId, URI apiBase, Duration timeout) {
        if (botToken == null || botToken.isBlank()) {
            throw new IllegalArgumentException("A Telegram channel needs the bot's token");
        }
        if (chatId == null || chatId.isBlank()) {
            throw new IllegalArgumentException("A Telegram channel needs the id of the chat to send to");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("The timeout must be positive");
        }
        this.token = botToken.strip();
        // Checked here, and without the token in the message: a character a URL cannot carry
        // would otherwise fail every send with an error that quotes the whole URL, token and all.
        if (!token.matches("[A-Za-z0-9:_-]+")) {
            throw new IllegalArgumentException("The Telegram bot token holds a character no token has; "
                    + "it looks like 123456789:AAH…, as BotFather gives it");
        }
        this.chatId = chatId.strip();
        this.sendMessage = URI.create(Objects.requireNonNull(apiBase, "apiBase").toString().replaceAll("/+$", "")
                + "/bot" + token + "/sendMessage");
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public String name() {
        return "telegram";
    }

    @Override
    public void send(Notification notification) throws IOException {
        ObjectNode body = JSON.createObjectNode();
        // A numeric id is sent as a number, a channel's @name as text; Telegram takes both.
        if (chatId.matches("-?\\d+")) {
            body.put("chat_id", Long.parseLong(chatId));
        } else {
            body.put("chat_id", chatId);
        }
        body.put("text", message(notification));
        body.put("disable_web_page_preview", true);

        HttpRequest request = HttpRequest.newBuilder(sendMessage)
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while sending to Telegram");
        } catch (IOException e) {
            throw new IOException("Could not reach Telegram: " + e.toString().replace(token, "…"), null);
        }
        JsonNode answer;
        try {
            answer = JSON.readTree(response.body());
        } catch (IOException e) {
            answer = null;
        }
        if (response.statusCode() != 200 || answer == null || !answer.path("ok").asBoolean(false)) {
            String description = answer == null ? "" : answer.path("description").asText("");
            throw new IOException("Telegram refused the message (HTTP " + response.statusCode() + ")"
                    + (description.isEmpty() ? "" : ": " + description.replace(token, "…")));
        }
    }

    static String message(Notification n) {
        String text = n.subject() + "\n\n" + n.text();
        if (text.length() <= MAX_LENGTH) {
            return text;
        }
        int end = MAX_LENGTH - 1;
        // Never cut between the two halves of a character outside the basic plane.
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    @Override
    public String toString() {
        return "TelegramChannel[chat " + chatId + "]";
    }
}
