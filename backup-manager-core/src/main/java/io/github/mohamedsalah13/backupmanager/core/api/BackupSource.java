package io.github.mohamedsalah13.backupmanager.core.api;

import io.github.mohamedsalah13.backupmanager.core.model.BackupType;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * Something that can be backed up and restored — a database, a directory tree, a
 * configuration store.
 *
 * <p>The contract is deliberately symmetric: {@link #dump} writes a payload to a stream
 * and {@link #restore} reads that same payload back. Compression, encryption, checksums,
 * fan-out to destinations and retention are the engine's job, so an implementation only
 * has to know how to serialise its own data.
 *
 * <p>Implementations must not close the stream they are given — the engine owns it and
 * has more work to do on the way out.
 */
public interface BackupSource extends AutoCloseable {

    /** Stable identifier persisted on every record, e.g. {@code "mysql"} or {@code "files"}. */
    String type();

    /** Human-readable description of what this instance points at, for logs and UI. */
    default String describe() {
        return type();
    }

    /**
     * Writes the raw payload to {@code out}. Do not close {@code out}.
     *
     * @throws Exception any failure; the engine wraps it and marks the run failed
     */
    void dump(BackupContext ctx, OutputStream out) throws Exception;

    /**
     * Reads a payload previously written by {@link #dump} and applies it. Do not close
     * {@code in}.
     *
     * <p>Restoring an incremental or differential backup calls this once for each backup of
     * its chain, oldest first, each applied on top of the ones before. A source that produces
     * those types must let a later backup's copy of an item replace an earlier one's: to decide
     * whether to overwrite an item, ask {@link RestoreContext#replacesExisting(String)} and
     * {@linkplain RestoreContext#markRestored mark} what was written, rather than
     * {@link RestoreContext#isReplaceExisting()}, which is false past the first backup.
     */
    void restore(RestoreContext ctx, InputStream in) throws Exception;

    /** Extension for the raw payload, before compression — {@code "sql"}, {@code "tar"}. */
    default String defaultExtension() {
        return "bin";
    }

    /** Backup types this source can actually produce. */
    default Set<BackupType> supportedTypes() {
        return EnumSet.of(BackupType.FULL);
    }

    /**
     * Checks reachability and configuration before a run starts, so a broken setup fails
     * fast and loudly instead of producing a half-written artifact.
     *
     * @throws io.github.mohamedsalah13.backupmanager.core.model.BackupException when unusable
     */
    default void validate() {
    }

    /**
     * Estimated payload size in bytes, or {@code -1} when unknown. Used only to turn an
     * indeterminate progress bar into a real one.
     */
    default long estimateSize() {
        return -1L;
    }

    /**
     * A target a restore test may really restore into and then remove: a new database on the
     * same server, or a file in {@code workDir}. The engine passes it to {@link #restore} as
     * the {@linkplain RestoreContext#getTargetOverride() target override}, and calls
     * {@link #dropScratchTarget} once the test ends, however it ends.
     *
     * <p>Return a target only when {@link #restore} honours that override: one that ignores it
     * would restore the test over the live data. A new name for every call, so two tests never
     * share one. Empty, the default, means this source has no such place, and a
     * {@link io.github.mohamedsalah13.backupmanager.core.model.RestoreTest.Method#SCRATCH SCRATCH}
     * test of it reads the backup through instead.
     *
     * @param workDir a directory of the test's own, deleted once the test ends
     */
    default Optional<String> scratchTarget(Path workDir) {
        return Optional.empty();
    }

    /**
     * Removes what a restore into a target from {@link #scratchTarget} created. Called whether
     * the restore succeeded or not, and only with a target this source returned.
     */
    default void dropScratchTarget(String target) throws Exception {
    }

    @Override
    default void close() throws Exception {
    }
}
