package io.github.mohamedsalah13.backupmanager.spring.notify;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.notify.BackupNotifier;
import io.github.mohamedsalah13.backupmanager.notify.EmailChannel;
import io.github.mohamedsalah13.backupmanager.notify.NotificationEvent;
import io.github.mohamedsalah13.backupmanager.notify.TelegramChannel;
import io.github.mohamedsalah13.backupmanager.notify.WebhookChannel;
import io.github.mohamedsalah13.backupmanager.spring.BackupAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Builds a {@link BackupNotifier} from {@code backup.notifications.*} and starts it, once a
 * channel is configured.
 *
 * <p>The class names types from {@code backup-manager-notify}, so it is only ever loaded when
 * that module is there: the condition on the class name is read without loading this class.
 * Without the module, {@link BackupNotificationModuleGuard} says which dependency is missing.
 */
@AutoConfiguration(after = BackupAutoConfiguration.class)
@ConditionalOnClass(name = BackupNotificationModuleGuard.NOTIFIER)
@ConditionalOnBean(BackupManager.class)
@Conditional(OnNotificationChannelCondition.class)
@EnableConfigurationProperties(BackupNotificationProperties.class)
public class BackupNotificationAutoConfiguration {

    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnMissingBean
    public BackupNotifier backupNotifier(BackupManager manager, BackupNotificationProperties properties) {
        BackupNotifier.Builder builder = BackupNotifier.builder(manager);
        addChannels(builder, properties);
        if (!properties.getEvents().isEmpty()) {
            builder.events(events(properties));
        }
        builder.staleAfter(properties.getStaleAfter());
        properties.getJobs().forEach((job, settings) -> {
            if (settings.getStaleAfter() != null) {
                builder.staleAfter(job, settings.getStaleAfter());
            }
        });
        if (properties.getStaleCheckInterval() != null) {
            builder.staleCheckInterval(properties.getStaleCheckInterval());
        }
        if (present(properties.getLocale())) {
            builder.locale(Locale.forLanguageTag(properties.getLocale().strip()));
        }
        if (present(properties.getZone())) {
            try {
                builder.zone(ZoneId.of(properties.getZone().strip()));
            } catch (RuntimeException e) {
                throw new BackupException.Configuration(
                        "backup.notifications.zone: not a time zone: " + properties.getZone(), e);
            }
        }
        builder.origin(properties.getOrigin());
        return builder.build();
    }

    private static void addChannels(BackupNotifier.Builder builder, BackupNotificationProperties properties) {
        BackupNotificationProperties.Webhook webhook = properties.getWebhook();
        if (present(webhook.getUrl())) {
            URI url;
            try {
                url = new URI(webhook.getUrl().strip());
            } catch (URISyntaxException e) {
                // The JDK's message quotes the whole URL, and its path is often the secret.
                throw new BackupException.Configuration("backup.notifications.webhook.url: not a valid URL ("
                        + e.getReason() + " at character " + (e.getIndex() + 1) + ")", null);
            }
            try {
                builder.channel(WebhookChannel.builder(url)
                        .headers(webhook.getHeaders())
                        .textField(webhook.getTextField())
                        .timeout(orDefault(webhook.getTimeout()))
                        .build());
            } catch (IllegalArgumentException e) {
                // Not the URL itself in the message: it may hold a token.
                throw new BackupException.Configuration("backup.notifications.webhook: " + e.getMessage(), null);
            }
        }
        BackupNotificationProperties.Telegram telegram = properties.getTelegram();
        if (present(telegram.getBotToken()) || present(telegram.getChatId())) {
            try {
                builder.channel(new TelegramChannel(telegram.getBotToken(), telegram.getChatId()));
            } catch (IllegalArgumentException e) {
                throw new BackupException.Configuration("backup.notifications.telegram: " + e.getMessage(), null);
            }
        }
        BackupNotificationProperties.Email email = properties.getEmail();
        if (present(email.getHost())) {
            try {
                builder.channel(EmailChannel.builder()
                        .host(email.getHost())
                        .port(email.getPort())
                        .security(security(email.getSecurity()))
                        .credentials(email.getUsername(), email.getPassword())
                        .from(email.getFrom())
                        .fromName(email.getFromName())
                        .to(email.getTo())
                        .timeout(orDefault(email.getTimeout()))
                        .build());
            } catch (IllegalArgumentException e) {
                throw new BackupException.Configuration("backup.notifications.email: " + e.getMessage(), null);
            }
        }
    }

    private static Set<NotificationEvent> events(BackupNotificationProperties properties) {
        Set<NotificationEvent> chosen = EnumSet.noneOf(NotificationEvent.class);
        for (String name : properties.getEvents()) {
            try {
                NotificationEvent event = NotificationEvent.valueOf(
                        name.strip().toUpperCase(Locale.ROOT).replace('-', '_'));
                if (event == NotificationEvent.TEST) {
                    throw new IllegalArgumentException();
                }
                chosen.add(event);
            } catch (IllegalArgumentException e) {
                throw new BackupException.Configuration("backup.notifications.events: unknown event '" + name
                        + "'; use failed, partial, recovered, stale or restore-test-failed");
            }
        }
        return chosen;
    }

    private static EmailChannel.Security security(String value) {
        String name = value == null || value.isBlank() ? "starttls" : value.strip().toUpperCase(Locale.ROOT);
        return Arrays.stream(EmailChannel.Security.values())
                .filter(s -> s.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "unknown security '" + value + "'; use starttls, ssl or none"));
    }

    private static Duration orDefault(Duration timeout) {
        return timeout != null ? timeout : Duration.ofSeconds(30);
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
