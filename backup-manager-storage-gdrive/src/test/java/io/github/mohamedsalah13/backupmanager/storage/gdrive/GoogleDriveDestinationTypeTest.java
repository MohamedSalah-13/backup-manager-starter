package io.github.mohamedsalah13.backupmanager.storage.gdrive;

import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Google Drive as settings name it (#19): offered with this module, its key file named by path. */
class GoogleDriveDestinationTypeTest {

    private final DestinationType drive = DestinationTypes.require(GoogleDriveDestinationType.ID);

    @TempDir
    Path temp;

    @Test
    void isOfferedWhenThisModuleIsOnTheClasspathAndNeedsAKeyFile() {
        assertThat(drive).isInstanceOf(GoogleDriveDestinationType.class);
        assertThat(drive.fields()).filteredOn(DestinationType.Field::required)
                .extracting(DestinationType.Field::key).containsExactly("serviceAccountKey");
        assertThat(drive.summary(Map.of("folderId", "1AbC", "serviceAccountKey", "key.json"))).isEqualTo("1AbC");
    }

    @Test
    void refusesNoKeyFileAndOneThatIsNotThere() {
        assertThatThrownBy(() -> drive.create("drive", Map.of("folderId", "1AbC")))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("no service account key file");
        assertThatThrownBy(() -> drive.create("drive",
                Map.of("serviceAccountKey", temp.resolve("missing.json").toString())))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("Could not initialise the Google Drive client");
    }
}
