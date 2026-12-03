package io.github.mohamedsalah13.backupmanager.spring.notify;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Matches when {@code backup.notifications} is on and names at least one channel. */
class OnNotificationChannelCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        BackupNotificationProperties properties = Binder.get(context.getEnvironment())
                .bind("backup.notifications", BackupNotificationProperties.class)
                .orElseGet(BackupNotificationProperties::new);
        if (!properties.isEnabled()) {
            return ConditionOutcome.noMatch("backup.notifications.enabled is false");
        }
        if (!properties.hasChannel()) {
            return ConditionOutcome.noMatch("backup.notifications names no channel");
        }
        return ConditionOutcome.match("backup.notifications names a channel");
    }
}
