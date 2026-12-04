package io.github.mohamedsalah13.backupmanager.core.settings;

import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Secrets held in memory only, gone when the application exits. For tests, and for an
 * application that asks for its passwords each time it starts.
 */
public final class InMemorySecretStore implements SecretStore {

    private final Map<String, char[]> secrets = new ConcurrentHashMap<>();

    @Override
    public Optional<char[]> get(String key) {
        char[] value = secrets.get(Objects.requireNonNull(key, "key"));
        return value == null ? Optional.empty() : Optional.of(value.clone());
    }

    @Override
    public void put(String key, char[] value) {
        Objects.requireNonNull(value, "value");
        char[] previous = secrets.put(Objects.requireNonNull(key, "key"), value.clone());
        clear(previous);
    }

    @Override
    public void remove(String key) {
        clear(secrets.remove(Objects.requireNonNull(key, "key")));
    }

    /** How many secrets are held. */
    public int size() {
        return secrets.size();
    }

    private static void clear(char[] value) {
        if (value != null) {
            Arrays.fill(value, '\0');
        }
    }
}
