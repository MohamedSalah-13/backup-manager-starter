package io.github.mohamedsalah13.backupmanager.cli;

import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.crypto.AesGcmEncryptor;
import io.github.mohamedsalah13.backupmanager.core.crypto.NoEncryption;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;

/**
 * The secrets a command needs, from an environment variable or typed at a prompt that does not
 * echo, never from the command line.
 */
final class Secrets {

    static final String PASSWORD_VARIABLE = "BACKUP_PASSWORD";
    static final String KEY_VARIABLE = "BACKUP_KEY";
    static final String DB_PASSWORD_VARIABLE = "BACKUP_DB_PASSWORD";

    private final Map<String, String> environment;
    private final BackupCli.Prompt prompt;

    Secrets(Map<String, String> environment, BackupCli.Prompt prompt) {
        this.environment = environment;
        this.prompt = prompt;
    }

    /**
     * What decrypts {@code artifact}: nothing for a backup that is not encrypted, otherwise a
     * password or a raw key, whichever its header says it was sealed with.
     *
     * @param passwordVariable the variable to read the password from, or null for {@value #PASSWORD_VARIABLE}
     * @param keyFile          a file holding the raw key, or null for {@value #KEY_VARIABLE}
     */
    Encryptor encryptorFor(Artifact artifact, String passwordVariable, String keyFile) throws IOException {
        if (!artifact.record().isEncrypted()) {
            return NoEncryption.INSTANCE;
        }
        AesGcmEncryptor.Header header = artifact.header().orElseThrow(() -> new BackupException.Crypto(
                "The manifest says " + artifact.file().getFileName() + " is encrypted, but the file does not"
                        + " start with this library's encryption header: it is damaged, or not that backup", null));
        if (!header.passwordBased()) {
            return AesGcmEncryptor.withKey(rawKey(keyFile));
        }
        String variable = passwordVariable != null ? passwordVariable : PASSWORD_VARIABLE;
        char[] password = secret(variable, "Password for " + artifact.file().getFileName());
        if (password == null) {
            throw new UsageException(artifact.file().getFileName() + " is encrypted. Set its password in "
                    + variable + ", or run the tool in a terminal to be asked for it.");
        }
        try {
            return AesGcmEncryptor.withPassword(password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    /**
     * A database account's password: from the variable, else asked, else none, which is what an
     * H2 or a local MySQL account often has.
     */
    String databasePassword(String variable, String account) {
        String name = variable != null ? variable : DB_PASSWORD_VARIABLE;
        char[] password = secret(name, "Password of the database account " + account);
        return password == null ? "" : new String(password);
    }

    private char[] secret(String variable, String label) {
        String value = environment.get(variable);
        if (value != null && !value.isEmpty()) {
            return value.toCharArray();
        }
        char[] typed = prompt.readSecret(label);
        return typed == null || typed.length == 0 ? null : typed;
    }

    /** A 32-byte key, as the bytes themselves or in Base64, from a file or {@value #KEY_VARIABLE}. */
    private byte[] rawKey(String keyFile) throws IOException {
        String encoded;
        if (keyFile != null) {
            byte[] bytes = Files.readAllBytes(Path.of(keyFile));
            if (bytes.length == 32) {
                return bytes;
            }
            encoded = new String(bytes, StandardCharsets.US_ASCII);
        } else {
            encoded = environment.get(KEY_VARIABLE);
            if (encoded == null || encoded.isBlank()) {
                throw new UsageException("The backup was encrypted with a raw key, not a password. Give the key"
                        + " in Base64 in " + KEY_VARIABLE + ", or the file that holds it with --key-file.");
            }
        }
        try {
            return Base64.getDecoder().decode(encoded.strip());
        } catch (IllegalArgumentException e) {
            throw new UsageException("The key is neither 32 bytes nor Base64 text");
        }
    }
}
