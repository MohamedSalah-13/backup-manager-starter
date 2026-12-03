package io.github.mohamedsalah13.backupmanager.spring.notify;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.notify.BackupNotifier;
import io.github.mohamedsalah13.backupmanager.notify.NotificationChannel;
import io.github.mohamedsalah13.backupmanager.notify.NotificationEvent;
import io.github.mohamedsalah13.backupmanager.spring.BackupAutoConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class BackupNotificationAutoConfigurationTest {

    @TempDir
    Path temp;

    private ApplicationContextRunner runner;

    @BeforeEach
    void setUp() throws IOException {
        Path data = Files.createDirectories(temp.resolve("data"));
        Files.writeString(data.resolve("report.txt"), "figures");
        runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BackupAutoConfiguration.class,
                        BackupNotificationAutoConfiguration.class, BackupNotificationModuleGuard.class))
                .withPropertyValues(
                        "backup.storage-root=" + slashes(temp.resolve("state")),
                        "backup.auto-start=false",
                        "backup.jobs.docs.source.type=files",
                        "backup.jobs.docs.source.paths[0]=" + slashes(data),
                        "backup.jobs.docs.destinations[0].type=local",
                        "backup.jobs.docs.destinations[0].path=" + slashes(temp.resolve("backups")));
    }

    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    @Test
    void nothingIsBuiltUntilAChannelIsConfigured() {
        runner.withPropertyValues("backup.notifications.stale-after=26h").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(BackupNotifier.class);
        });
        // What "url: ${BACKUP_WEBHOOK_URL:}" gives while the variable is unset.
        runner.withPropertyValues("backup.notifications.webhook.url=",
                "backup.notifications.telegram.bot-token=",
                "backup.notifications.telegram.chat-id= ",
                "backup.notifications.email.host=").run(context -> {
            assertThat(context).as("blank values are no channel").hasNotFailed();
            assertThat(context).doesNotHaveBean(BackupNotifier.class);
        });
    }

    @Test
    void everyConfiguredChannelIsBuiltAndTheNotifierStarted() {
        runner.withPropertyValues(
                "backup.notifications.events=failed,stale",
                "backup.notifications.stale-after=26h",
                "backup.notifications.jobs.docs.stale-after=0",
                "backup.notifications.locale=ar",
                "backup.notifications.zone=Africa/Cairo",
                "backup.notifications.origin=Branch 3",
                "backup.notifications.webhook.url=https://hooks.example.com/backup",
                "backup.notifications.webhook.headers.Authorization=Bearer abc",
                "backup.notifications.telegram.bot-token=123:abc",
                "backup.notifications.telegram.chat-id=42",
                "backup.notifications.email.host=smtp.example.com",
                "backup.notifications.email.username=backups@example.com",
                "backup.notifications.email.password=secret",
                "backup.notifications.email.from=backups@example.com",
                "backup.notifications.email.to=it@example.com,owner@example.com").run(context -> {
            assertThat(context).hasNotFailed();
            BackupNotifier notifier = context.getBean(BackupNotifier.class);
            assertThat(notifier.isStarted()).isTrue();
            assertThat(notifier.getChannels()).extracting(NotificationChannel::name)
                    .containsExactly("webhook", "telegram", "email");
            assertThat(notifier.getEvents()).containsExactlyInAnyOrder(NotificationEvent.FAILED, NotificationEvent.STALE);
            assertThat(notifier.staleAfter("docs")).as("left out by its own setting").isEmpty();
            assertThat(notifier.staleAfter("other")).contains(Duration.ofHours(26));
        });
    }

    @Test
    void switchedOffItIsNotBuilt() {
        runner.withPropertyValues("backup.notifications.enabled=false",
                "backup.notifications.telegram.bot-token=123:abc",
                "backup.notifications.telegram.chat-id=42").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(BackupNotifier.class);
        });
    }

    @Test
    void aHalfConfiguredChannelStopsTheApplicationSayingWhatIsMissing() {
        runner.withPropertyValues("backup.notifications.telegram.bot-token=123:abc").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("backup.notifications.telegram")
                    .hasMessageContaining("chat");
        });
        runner.withPropertyValues("backup.notifications.email.host=smtp.example.com",
                "backup.notifications.email.from=backups@example.com").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("backup.notifications.email")
                    .hasMessageContaining("recipient");
        });
        runner.withPropertyValues("backup.notifications.events=failed,broken",
                "backup.notifications.webhook.url=https://hooks.example.com/backup").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("unknown event 'broken'");
        });
    }

    @Test
    void aMalformedUrlOrTokenStopsTheApplicationWithoutRepeatingIt() {
        runner.withPropertyValues("backup.notifications.webhook.url=https://hooks.example.com/hooks/hidden part")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .hasMessageContaining("backup.notifications.webhook.url")
                            .hasMessageContaining("not a valid URL");
                    assertThat(everything(context.getStartupFailure())).doesNotContain("hidden");
                });
        runner.withPropertyValues("backup.notifications.telegram.bot-token=123456:hidden part",
                "backup.notifications.telegram.chat-id=42").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause()
                    .hasMessageContaining("backup.notifications.telegram")
                    .hasMessageContaining("token");
            assertThat(everything(context.getStartupFailure())).doesNotContain("hidden");
        });
    }

    /** The whole failure as it would reach a log: every message and every cause. */
    private static String everything(Throwable failure) {
        StringWriter out = new StringWriter();
        failure.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    @Test
    void withoutTheModuleAChannelNamesTheDependencyToAdd() {
        ApplicationContextRunner withoutModule = runner.withClassLoader(new FilteredClassLoader(BackupNotifier.class));

        withoutModule.run(context -> {
            assertThat(context).as("no channel, so nothing is needed").hasNotFailed();
            assertThat(context).hasSingleBean(BackupManager.class);
        });
        withoutModule.withPropertyValues("backup.notifications.webhook.url=https://hooks.example.com/backup")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .hasMessageContaining("backup-manager-notify")
                            .hasMessageContaining("<artifactId>backup-manager-notify</artifactId>");
                });
    }

    @Test
    void aFailedBackupReachesTheWebhook() throws Exception {
        BlockingQueue<JsonNode> posted = new LinkedBlockingQueue<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            posted.add(new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes()));
            exchange.sendResponseHeaders(204, -1);
            try (OutputStream ignored = exchange.getResponseBody()) {
                // no body
            }
        });
        server.start();
        try {
            runner.withPropertyValues(
                    "backup.jobs.docs.source.paths[0]=" + slashes(temp.resolve("missing")),
                    "backup.jobs.docs.max-retries=0",
                    "backup.notifications.locale=en",
                    "backup.notifications.webhook.url=http://127.0.0.1:" + server.getAddress().getPort() + "/hook")
                    .run(context -> {
                        BackupManager manager = context.getBean(BackupManager.class);
                        assertThat(manager.backupNow("docs").getStatus()).isEqualTo(BackupStatus.FAILED);

                        JsonNode body = posted.poll(20, TimeUnit.SECONDS);
                        assertThat(body).isNotNull();
                        assertThat(body.path("event").asText()).isEqualTo("FAILED");
                        assertThat(body.path("job").asText()).isEqualTo("docs");
                        assertThat(body.path("subject").asText()).isEqualTo("Backup failed: docs");
                    });
        } finally {
            server.stop(0);
        }
    }
}
