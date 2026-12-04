package io.github.mohamedsalah13.backupmanager.core.settings;

import java.io.IOException;
import java.util.Optional;

/**
 * Where the secrets of a {@link BackupSettings} are kept: the encryption password, the ones it
 * replaced, and a cloud destination's keys and tokens. Never in the settings file itself, which
 * an application may copy, share, or back up along with everything else.
 *
 * <p>The library ships {@link FileSecretStore}, a file that only the user who wrote it can read,
 * and {@link InMemorySecretStore}. An application that wants the operating system's own store,
 * such as Windows Credential Manager or the macOS keychain, implements this interface over it.
 *
 * <p>Keys are plain strings that {@link BackupSettings} makes up; an implementation stores them
 * as they are. Implementations must be safe to call from several threads.
 */
public interface SecretStore {

    /** The secret stored under {@code key}, or empty. The array is a copy the caller may clear. */
    Optional<char[]> get(String key) throws IOException;

    /** Stores {@code value} under {@code key}, replacing what was there. */
    void put(String key, char[] value) throws IOException;

    /** Removes the secret under {@code key}. Nothing happens when there is none. */
    void remove(String key) throws IOException;
}
