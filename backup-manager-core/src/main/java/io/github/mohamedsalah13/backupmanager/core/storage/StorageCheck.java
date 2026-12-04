package io.github.mohamedsalah13.backupmanager.core.storage;

import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Tests a destination the way a backup uses it: writes a small file, reads it back, deletes it,
 * and checks it is gone. A destination that only answers a listing can still refuse a write, so
 * nothing less shows that backups will reach it.
 *
 * <pre>{@code
 * try (StorageProvider nas = LocalStorageProvider.networkShare("nas", "\\\\nas\\backups")) {
 *     StorageCheck.Result result = StorageCheck.run(nas);
 *     if (!result.ok()) {
 *         System.out.println(result.failedStep() + ": " + result.error());
 *     }
 * }
 * }</pre>
 *
 * <p>The test file is named {@code backup-manager-check-<random>.tmp}, at the destination's root,
 * and is deleted again whatever went wrong after it was written. The destination is initialised
 * as a backup would initialise it, so a missing local folder or bucket that the destination
 * creates is created here too. The caller owns the provider and closes it.
 */
public final class StorageCheck {

    /** The test file's size: enough to cross a buffer, small enough for a slow link. */
    static final int TEST_BYTES = 16 * 1024;
    static final String TEST_FILE_PREFIX = "backup-manager-check-";

    private StorageCheck() {
    }

    /** The steps of a check, in the order they run. */
    public enum Step {
        /** {@link StorageProvider#init()}: reaching the destination and its folder or bucket. */
        CONNECT,
        /** Storing the test file. */
        WRITE,
        /** Fetching it back and comparing it with what was written. */
        READ,
        /** Deleting it, and finding it gone. */
        DELETE
    }

    /**
     * What a check found.
     *
     * @param failedStep     the step that failed, or {@code null} when every step passed
     * @param error          what went wrong, as the destination said it, or {@code null}
     * @param availableSpace free space in bytes, or {@code -1} when the destination does not say
     * @param took           how long the check took
     */
    public record Result(Step failedStep, String error, long availableSpace, Duration took) {

        public boolean ok() {
            return failedStep == null;
        }
    }

    /** Runs the check. Never throws: a failure is in the result. */
    public static Result run(StorageProvider provider) {
        Objects.requireNonNull(provider, "provider");
        long started = System.nanoTime();
        Step step = Step.CONNECT;
        String stored = null;
        Path written = null;
        Path fetched = null;
        try {
            provider.init();

            step = Step.WRITE;
            byte[] content = content();
            written = Files.createTempFile(TEST_FILE_PREFIX, ".tmp");
            Files.write(written, content);
            stored = provider.store(written, TEST_FILE_PREFIX + UUID.randomUUID() + ".tmp", ProgressCallback.NOOP);

            step = Step.READ;
            fetched = Files.createTempFile(TEST_FILE_PREFIX, ".read");
            provider.fetch(stored, fetched, ProgressCallback.NOOP);
            if (!Arrays.equals(Files.readAllBytes(fetched), content)) {
                throw new IOException("The file read back is not the one written");
            }

            step = Step.DELETE;
            provider.delete(stored);
            if (provider.exists(stored)) {
                throw new IOException("The test file " + stored + " is still there after it was deleted");
            }
            stored = null;
            return new Result(null, null, space(provider), since(started));
        } catch (Exception e) {
            return new Result(step, describe(e), space(provider), since(started));
        } finally {
            if (stored != null) {
                try {
                    provider.delete(stored);
                } catch (Exception ignored) {
                    // The check already failed; its own error is the one to report.
                }
            }
            deleteQuietly(written);
            deleteQuietly(fetched);
        }
    }

    private static byte[] content() {
        byte[] content = new byte[TEST_BYTES];
        ThreadLocalRandom.current().nextBytes(content);
        byte[] label = "backup-manager connection test; safe to delete\n".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(label, 0, content, 0, label.length);
        return content;
    }

    private static long space(StorageProvider provider) {
        try {
            return provider.availableSpace();
        } catch (RuntimeException e) {
            return -1L;
        }
    }

    private static Duration since(long started) {
        return Duration.ofNanos(System.nanoTime() - started);
    }

    private static String describe(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return message;
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // A temporary file; the system cleans its temp folder.
        }
    }
}
