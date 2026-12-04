package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A destination with a secret, registered for these tests through
 * {@code src/test/resources/META-INF/services}, as a cloud module registers its own.
 */
public final class TestVaultType implements DestinationType {

    static final String ID = "test-vault";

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
        return new LocalStorageProvider(name, Path.of(values.get("folder")));
    }
}
