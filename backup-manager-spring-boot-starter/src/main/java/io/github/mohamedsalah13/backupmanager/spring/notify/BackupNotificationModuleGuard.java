package io.github.mohamedsalah13.backupmanager.spring.notify;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.spring.BackupAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

/**
 * Stops the application with a message naming the dependency to add when
 * {@code backup.notifications} names a channel but {@code backup-manager-notify} is not on the
 * classpath, rather than leaving the notifications silently off.
 */
@AutoConfiguration(after = BackupAutoConfiguration.class)
@ConditionalOnMissingClass(BackupNotificationModuleGuard.NOTIFIER)
@ConditionalOnBean(BackupManager.class)
@Conditional(OnNotificationChannelCondition.class)
@EnableConfigurationProperties(BackupNotificationProperties.class)
public class BackupNotificationModuleGuard {

    static final String NOTIFIER = "io.github.mohamedsalah13.backupmanager.notify.BackupNotifier";

    @Bean
    public Missing backupNotificationModuleMissing() {
        throw new BackupException.Configuration(
                "backup.notifications names a channel, which needs the optional module "
                        + "'backup-manager-notify'. Add it to your dependencies:\n"
                        + "  <dependency>\n"
                        + "    <groupId>io.github.mohamedsalah13</groupId>\n"
                        + "    <artifactId>backup-manager-notify</artifactId>\n"
                        + "  </dependency>");
    }

    /** Never made: the bean that would be one fails instead. */
    public static final class Missing {

        private Missing() {
        }
    }
}
