package io.github.mohamedsalah13.backupmanager.core.settings;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A folder: on this machine, a mapped drive, or a network share such as {@code \\nas\backups}.
 * Made into a {@link LocalStorageProvider} that creates the folder when it is missing.
 */
public final class LocalDestinationType implements DestinationType {

    public static final String ID = "local";
    public static final String PATH = "path";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Folder or network share";
    }

    @Override
    public List<Field> fields() {
        return List.of(new Field(PATH, Kind.FOLDER, true, "Folder",
                "A folder on this computer, a mapped drive, or a share such as \\\\nas\\backups"));
    }

    @Override
    public StorageProvider create(String name, Map<String, String> values) {
        String path = values.get(PATH);
        if (path == null || path.isBlank()) {
            throw new BackupException.Configuration("Destination '" + name + "' has no folder");
        }
        try {
            return new LocalStorageProvider(name, Path.of(path.trim()), true);
        } catch (InvalidPathException e) {
            throw new BackupException.Configuration(
                    "Destination '" + name + "' names a folder that is not a valid path: " + path, e);
        }
    }
}
