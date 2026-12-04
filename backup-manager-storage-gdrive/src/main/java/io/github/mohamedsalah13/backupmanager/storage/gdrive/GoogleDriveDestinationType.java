package io.github.mohamedsalah13.backupmanager.storage.gdrive;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A Google Drive folder reached through a service account, for
 * {@link io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings}. Registered with
 * {@link java.util.ServiceLoader}, so settings offer it whenever this module is on the classpath.
 *
 * <p>The settings keep the key file's path, not its content: the file stays where the user put
 * it, and is read each time the destination is made.
 */
public final class GoogleDriveDestinationType implements DestinationType {

    public static final String ID = "gdrive";

    static final String KEY_FILE = "serviceAccountKey";
    static final String FOLDER_ID = "folderId";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Google Drive (service account)";
    }

    @Override
    public List<Field> fields() {
        return List.of(
                new Field(KEY_FILE, Kind.FILE, true, "Service account key file",
                        "The JSON key downloaded from the Google Cloud console"),
                new Field(FOLDER_ID, Kind.TEXT, false, "Folder ID",
                        "A folder shared with the service account, which has no storage of its own"));
    }

    @Override
    public StorageProvider create(String name, Map<String, String> values) {
        String keyFile = value(values, KEY_FILE);
        if (keyFile == null) {
            throw new BackupException.Configuration("Destination '" + name + "' has no service account key file");
        }
        Path key;
        try {
            key = Path.of(keyFile);
        } catch (InvalidPathException e) {
            throw new BackupException.Configuration(
                    "Destination '" + name + "' names a key file that is not a valid path: " + keyFile, e);
        }
        return GoogleDriveStorageProvider.builder()
                .name(name)
                .serviceAccountKey(key)
                .rootFolderId(value(values, FOLDER_ID))
                .build();
    }

    @Override
    public String summary(Map<String, String> values) {
        String folder = value(values, FOLDER_ID);
        if (folder != null) {
            return folder;
        }
        String keyFile = value(values, KEY_FILE);
        return keyFile != null ? keyFile : "";
    }

    private static String value(Map<String, String> values, String key) {
        String value = values.get(key);
        return value == null || value.isBlank() ? null : value.trim();
    }
}
