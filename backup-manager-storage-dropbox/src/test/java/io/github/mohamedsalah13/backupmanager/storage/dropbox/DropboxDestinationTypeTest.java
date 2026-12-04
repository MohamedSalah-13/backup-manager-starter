package io.github.mohamedsalah13.backupmanager.storage.dropbox;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationTypes;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Dropbox as settings name it (#19): offered with this module, its secret and tokens kept out of the settings. */
class DropboxDestinationTypeTest {

    private final DestinationType dropbox = DestinationTypes.require(DropboxDestinationType.ID);

    @Test
    void isOfferedWhenThisModuleIsOnTheClasspathWithItsSecretsMarked() {
        assertThat(dropbox).isInstanceOf(DropboxDestinationType.class);
        assertThat(dropbox.fields()).filteredOn(DestinationType.Field::isSecret)
                .extracting(DestinationType.Field::key)
                .containsExactly("appSecret", "refreshToken", "accessToken");
    }

    @Test
    void makesADestinationFromARefreshTokenOrAnAccessToken() throws Exception {
        try (StorageProvider provider = dropbox.create("cloud", Map.of(
                "refreshToken", "refresh", "appKey", "key", "appSecret", "secret", "rootPath", "/erp"))) {
            assertThat(provider.name()).isEqualTo("cloud");
        }
        try (StorageProvider provider = dropbox.create("trial", Map.of("accessToken", "short-lived"))) {
            assertThat(provider.name()).isEqualTo("trial");
        }
        assertThat(dropbox.summary(Map.of())).isEqualTo("/backups");
    }

    @Test
    void refusesARefreshTokenWithoutItsAppAndNoTokenAtAll() {
        assertThatThrownBy(() -> dropbox.create("cloud", Map.of("refreshToken", "refresh", "appKey", "key")))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("needs the app key and secret too");
        assertThatThrownBy(() -> dropbox.create("cloud", Map.of("rootPath", "/erp")))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("needs a refresh token");
    }
}
