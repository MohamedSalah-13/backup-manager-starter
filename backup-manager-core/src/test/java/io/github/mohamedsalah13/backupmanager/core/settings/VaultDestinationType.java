package io.github.mohamedsalah13.backupmanager.core.settings;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A destination with a secret, registered for the tests through
 * {@code src/test/resources/META-INF/services}: a folder that opens only with its token, the way a
 * cloud destination needs its key.
 */
public final class VaultDestinationType implements DestinationType {

    public static final String ID = "test-vault";
    public static final String TOKEN = "open sesame";

    /** The token the last destination was made with. */
    static volatile String lastToken;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Test vault";
    }

    @Override
    public List<Field> fields() {
        return List.of(
                new Field("folder", Kind.FOLDER, true, "Folder", null),
                new Field("token", Kind.SECRET, true, "Token", "The vault opens only with it"));
    }

    @Override
    public StorageProvider create(String name, Map<String, String> values) {
        lastToken = values.get("token");
        if (!TOKEN.equals(lastToken)) {
            throw new BackupException.Configuration("The vault '" + name + "' refuses that token");
        }
        return new LocalStorageProvider(name, Path.of(values.get("folder")));
    }
}
