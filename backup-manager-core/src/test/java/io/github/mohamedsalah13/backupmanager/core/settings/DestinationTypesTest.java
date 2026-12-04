package io.github.mohamedsalah13.backupmanager.core.settings;

import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The destinations settings can name: the local folder always, the rest as their modules bring them (#19). */
class DestinationTypesTest {

    @TempDir
    Path temp;

    @Test
    void theLocalFolderComesFirstAndARegisteredTypeIsFound() {
        assertThat(DestinationTypes.available()).extracting(DestinationType::id)
                .startsWith(LocalDestinationType.ID)
                .contains(VaultDestinationType.ID)
                .doesNotHaveDuplicates();
        assertThat(DestinationTypes.find(VaultDestinationType.ID)).isPresent();
    }

    @Test
    void aTypeFromAMissingModuleNamesTheModule() {
        assertThat(DestinationTypes.find("dropbox")).isEmpty();

        assertThatThrownBy(() -> DestinationTypes.require("dropbox"))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("io.github.mohamedsalah13:backup-manager-storage-dropbox");
        assertThatThrownBy(() -> DestinationTypes.require("ftp"))
                .hasMessageContaining("Unknown destination type 'ftp'")
                .hasMessageContaining(LocalDestinationType.ID);
    }

    @Test
    void theLocalFolderMakesALocalDestination() {
        DestinationType local = DestinationTypes.require(LocalDestinationType.ID);
        Path folder = temp.resolve("backups");

        var provider = local.create("disk", Map.of(LocalDestinationType.PATH, "  " + folder + "  "));

        assertThat(provider).isInstanceOf(LocalStorageProvider.class);
        assertThat(provider.name()).isEqualTo("disk");
        assertThat(((LocalStorageProvider) provider).getRoot()).isEqualTo(folder.toAbsolutePath().normalize());
        assertThat(local.summary(Map.of(LocalDestinationType.PATH, folder.toString()))).isEqualTo(folder.toString());
        assertThatThrownBy(() -> local.create("disk", Map.of()))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("has no folder");
    }
}
