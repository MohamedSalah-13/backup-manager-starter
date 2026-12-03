package io.github.mohamedsalah13.backupmanager.notify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The webhook and Telegram channels against a local HTTP server. */
class HttpChannelsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    /** Made for each run, so no token is written in the source. */
    private static final String TOKEN = "123456:" + UUID.randomUUID();

    private HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String answer = "{\"ok\":true}";

    record Request(String method, String path, String contentType, String authorization, JsonNode body) {
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    JSON.readTree(body)));
            byte[] reply = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, reply.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(reply);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        try {
            server.stop(0);
        } catch (IllegalStateException alreadyStopped) {
            // Some tests stop it themselves.
        }
    }

    private URI url(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private static Notification failed() {
        BackupRecord run = new BackupRecord();
        run.setJobName("erp");
        run.setStatus(BackupStatus.PARTIAL);
        run.setStartedAt(Instant.parse("2026-12-03T02:30:00Z"));
        run.setFinishedAt(Instant.parse("2026-12-03T02:31:07Z"));
        run.setFileName("erp-20261203-023000.sql.gz.enc");
        run.setStoredSize(4096);
        run.addLocation(StoredLocation.success("nas", "/backups/erp/erp-20261203-023000.sql.gz.enc", 4096));
        run.addLocation(StoredLocation.failure("s3", null, "Access Denied"));
        return new Notification(NotificationEvent.PARTIAL, "erp", run, null, Instant.parse("2026-12-03T02:31:08Z"),
                "shop-1", "Backup stored only in part: erp", "The backup of erp ...\nNot stored on s3: Access Denied");
    }

    @Test
    void theWebhookGetsEveryFactAsJson() throws Exception {
        WebhookChannel.builder(url("/hooks/backup")).header("Authorization", "Bearer abc").build().send(failed());

        assertThat(requests).hasSize(1);
        Request request = requests.get(0);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/hooks/backup");
        assertThat(request.contentType()).startsWith("application/json");
        assertThat(request.authorization()).isEqualTo("Bearer abc");
        JsonNode body = request.body();
        assertThat(body.path("event").asText()).isEqualTo("PARTIAL");
        assertThat(body.path("job").asText()).isEqualTo("erp");
        assertThat(body.path("origin").asText()).isEqualTo("shop-1");
        assertThat(body.path("subject").asText()).isEqualTo("Backup stored only in part: erp");
        assertThat(body.path("record").path("status").asText()).isEqualTo("PARTIAL");
        assertThat(body.path("record").path("finishedAt").asText()).isEqualTo("2026-12-03T02:31:07Z");
        assertThat(body.path("record").path("locations")).hasSize(2);
        assertThat(body.path("record").path("locations").get(1).path("failure").asText()).isEqualTo("Access Denied");
    }

    @Test
    void aChatServiceGetsOnlyItsTextField() throws Exception {
        WebhookChannel.builder(url("/discord")).textField("content").build().send(failed());

        JsonNode body = requests.get(0).body();
        assertThat(body.size()).isEqualTo(1);
        assertThat(body.path("content").asText()).startsWith("Backup stored only in part: erp\n\nThe backup of erp");
    }

    @Test
    void aRefusalIsAnErrorThatDoesNotShowTheSecretPartOfTheUrl() {
        status = 500;
        WebhookChannel channel = new WebhookChannel(url("/hooks/T000/B000/secret-part"));

        assertThatThrownBy(() -> channel.send(failed()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("HTTP 500")
                .hasMessageContaining("http://127.0.0.1:")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("secret-part"));
        assertThat(channel.toString()).doesNotContain("secret-part");
    }

    @Test
    void anUnreachableWebhookIsAnErrorThatDoesNotShowTheSecretPartOfTheUrl() {
        URI gone = url("/hooks/secret-part");
        server.stop(0);

        assertThatThrownBy(() -> WebhookChannel.builder(gone).timeout(Duration.ofSeconds(5)).build().send(failed()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Could not post to the webhook")
                .satisfies(e -> assertThat(e.toString()).doesNotContain("secret-part"));
    }

    @Test
    void telegramGetsThePlainTextForTheChat() throws Exception {
        new TelegramChannel(TOKEN, "-1001234567890", url(""), Duration.ofSeconds(10)).send(failed());

        Request request = requests.get(0);
        assertThat(request.path()).isEqualTo("/bot" + TOKEN + "/sendMessage");
        assertThat(request.body().path("chat_id").isNumber()).isTrue();
        assertThat(request.body().path("chat_id").asLong()).isEqualTo(-1001234567890L);
        assertThat(request.body().path("text").asText())
                .isEqualTo("Backup stored only in part: erp\n\nThe backup of erp ...\nNot stored on s3: Access Denied");

        new TelegramChannel(TOKEN, "@shop_backups", url(""), Duration.ofSeconds(10)).send(failed());
        assertThat(requests.get(1).body().path("chat_id").asText()).isEqualTo("@shop_backups");
    }

    @Test
    void aTelegramRefusalSaysWhyAndNeverShowsTheToken() {
        status = 400;
        answer = "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: chat not found\"}";

        assertThatThrownBy(() -> new TelegramChannel(TOKEN, "42", url(""), Duration.ofSeconds(10)).send(failed()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("chat not found")
                .satisfies(e -> assertThat(e.toString()).doesNotContain(TOKEN));

        server.stop(0);
        assertThatThrownBy(() -> new TelegramChannel(TOKEN, "42", url(""), Duration.ofSeconds(5)).send(failed()))
                .isInstanceOf(IOException.class)
                .satisfies(e -> assertThat(e.toString()).doesNotContain(TOKEN));
    }

    @Test
    void aMessageTooLongForTelegramIsCutWithoutSplittingACharacter() {
        String text = "😀".repeat(TelegramChannel.MAX_LENGTH);
        Notification n = new Notification(NotificationEvent.FAILED, "erp", null, null, Instant.now(), "x", "s", text);

        String message = TelegramChannel.message(n);
        assertThat(message.length()).isLessThanOrEqualTo(TelegramChannel.MAX_LENGTH);
        assertThat(message).endsWith("…");
        assertThat(Character.isHighSurrogate(message.charAt(message.length() - 2))).isFalse();
    }
}
