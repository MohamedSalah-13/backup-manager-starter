package io.github.mohamedsalah13.backupmanager.core.settings;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.mohamedsalah13.backupmanager.core.util.ProcessRunner;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Secrets in a file of their own, which only the user who wrote it can read: an access list with
 * the owner as its only entry on Windows, mode {@code 0600} elsewhere
 * ({@link ProcessRunner#restrictToOwner}).
 *
 * <p>That is the protection it gives, and the only one: the values are written as they are, the
 * way Git's {@code store} credential helper keeps them. It keeps secrets out of the settings
 * file, which an application may copy, share or back up, and away from the machine's other
 * users. It does not hide them from programs that run as the same user; an application that
 * needs that keeps them in the operating system's store with a {@link SecretStore} of its own.
 *
 * <p>Keep the file out of what the backups copy, unless they are encrypted.
 *
 * <p>Every change rewrites the file through a temporary one beside it, restricted before anything
 * is written to it and then moved over the old one, so the secrets are never readable by others,
 * even for a moment, and a crash leaves the old file or the new one. Each call reads the file
 * again, so two stores on the same file see each other's changes.
 */
public final class FileSecretStore implements SecretStore {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final TypeReference<Map<String, String>> SECRETS = new TypeReference<>() {
    };

    private final Path file;

    public FileSecretStore(Path file) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath().normalize();
    }

    public Path getFile() {
        return file;
    }

    @Override
    public synchronized Optional<char[]> get(String key) throws IOException {
        Objects.requireNonNull(key, "key");
        String value = read().get(key);
        return value == null ? Optional.empty() : Optional.of(value.toCharArray());
    }

    @Override
    public synchronized void put(String key, char[] value) throws IOException {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        Map<String, String> secrets = read();
        secrets.put(key, new String(value));
        write(secrets);
    }

    @Override
    public synchronized void remove(String key) throws IOException {
        Objects.requireNonNull(key, "key");
        Map<String, String> secrets = read();
        if (secrets.remove(key) != null) {
            write(secrets);
        }
    }

    private Map<String, String> read() throws IOException {
        if (!Files.exists(file)) {
            return new LinkedHashMap<>();
        }
        Map<String, String> secrets = MAPPER.readValue(file.toFile(), SECRETS);
        return secrets != null ? new LinkedHashMap<>(secrets) : new LinkedHashMap<>();
    }

    private void write(Map<String, String> secrets) throws IOException {
        Path folder = file.getParent();
        Files.createDirectories(folder);
        Path partial = Files.createTempFile(folder, file.getFileName() + ".", ".tmp");
        try {
            // Before the first byte: a file made in a shared folder starts with the folder's access.
            ProcessRunner.restrictToOwner(partial);
            try (OutputStream out = Files.newOutputStream(partial)) {
                MAPPER.writeValue(out, secrets);
            }
            try {
                Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    @Override
    public String toString() {
        return "FileSecretStore[" + file + "]";
    }
}
