package io.github.mohamedsalah13.backupmanager.core.api;

import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Options and callbacks for a restore. Restores are destructive by nature, so the flags
 * here are deliberately explicit rather than inferred.
 *
 * <p>Restoring an incremental or differential backup replays a chain, the full backup first,
 * and each backup of it gets a context of its own, made from the one before by
 * {@link #nextLink}. A later backup is applied on top of the earlier ones: it never drops
 * what they wrote ({@link #isReplaceExisting()} is false), but what it holds is newer, so
 * a source that writes item by item replaces their copy of an item
 * ({@link #replacesExisting(String)}).
 */
public final class RestoreContext {

    private final BackupRecord record;
    private final Path workDir;
    private final ProgressCallback progress;
    private final AtomicBoolean cancelled;

    /**
     * Drop and recreate existing objects instead of merging into them. Only ever true on the
     * first backup of a chain: dropping on a later one would drop what the earlier ones wrote.
     */
    private boolean replaceExisting;
    /** Keep going after an individual statement or entry fails. */
    private boolean continueOnError;
    /** Restore into this target instead of the one recorded in the backup. */
    private String targetOverride;
    /** Validate only: read the whole artifact and report, but change nothing. */
    private boolean dryRun;

    /** Where this backup sits in the chain the restore replays, oldest first. */
    private int chainIndex;
    private int chainLength = 1;
    /** The context of the backup that anchors the chain: this one, unless {@link #nextLink} made it. */
    private final RestoreContext anchor;
    /** What the backups of this restore wrote, for a later one to replace; one set for the whole chain. */
    private final Set<String> restored;

    public RestoreContext(BackupRecord record, Path workDir,
                          ProgressCallback progress, AtomicBoolean cancelled) {
        this(record, workDir, progress, cancelled, null);
    }

    private RestoreContext(BackupRecord record, Path workDir, ProgressCallback progress,
                           AtomicBoolean cancelled, RestoreContext anchor) {
        this.record = record;
        this.workDir = workDir;
        this.progress = progress != null ? progress : ProgressCallback.NOOP;
        this.cancelled = cancelled != null ? cancelled : new AtomicBoolean(false);
        this.anchor = anchor != null ? anchor : this;
        this.restored = anchor != null ? anchor.restored : ConcurrentHashMap.newKeySet();
    }

    public BackupRecord getRecord() {
        return record;
    }

    public Path getWorkDir() {
        return workDir;
    }

    public ProgressCallback getProgress() {
        return progress;
    }

    /**
     * Whether this backup may drop and recreate what is at the target before applying itself.
     * False on every backup of a chain but the first, whatever the restore asked: they merge
     * into what the earlier ones wrote. A source that writes item by item, such as files, asks
     * {@link #replacesExisting(String)} instead.
     */
    public boolean isReplaceExisting() {
        return replaceExisting;
    }

    public RestoreContext setReplaceExisting(boolean replaceExisting) {
        this.replaceExisting = replaceExisting;
        return this;
    }

    /**
     * Whether an item already at the target gives way to this backup's copy of it: always when
     * an earlier backup of this restore wrote it, because a later backup of a chain holds the
     * newer version; otherwise when the restore replaces existing data. So with
     * {@code replaceExisting} off, only what was at the target before the restore began is kept.
     *
     * <p>A source that answers this has to {@link #markRestored mark} what it writes.
     *
     * @param key how the source names the item, the same on every backup of the chain: a file's
     *            path relative to the target, a record's key
     */
    public boolean replacesExisting(String key) {
        return replaceExisting || anchor.replaceExisting || restored.contains(key);
    }

    /**
     * Notes that this backup wrote {@code key}, so that a later backup of the same restore
     * replaces it (see {@link #replacesExisting}). Kept in memory for the length of the restore,
     * one entry per item, and only while a later backup is still to come and the restore keeps
     * existing data; otherwise there is nothing to remember and this does nothing.
     */
    public void markRestored(String key) {
        if (chainIndex < chainLength - 1 && !anchor.replaceExisting) {
            restored.add(key);
        }
    }

    /**
     * Where this backup sits in the chain the restore replays, oldest first: 0 for the full
     * backup that anchors it, and for a backup restored on its own.
     */
    public int getChainIndex() {
        return chainIndex;
    }

    /** How many backups the restore replays: 1 for a full backup, more for a chain. */
    public int getChainLength() {
        return chainLength;
    }

    /** Sets how many backups the restore replays; the engine sets it on the first one's context. */
    public RestoreContext setChainLength(int chainLength) {
        if (chainLength < 1) {
            throw new IllegalArgumentException("A restore replays at least one backup, not " + chainLength);
        }
        this.chainLength = chainLength;
        return this;
    }

    /**
     * The context of the next backup of the chain, to be applied on top of this one. It keeps
     * the restore's target, dry run and error handling, shares what this restore has
     * {@linkplain #markRestored written} so far, and does not
     * {@linkplain #isReplaceExisting() replace existing data}. The engine makes these; a source
     * has no reason to.
     *
     * @throws IllegalStateException when this is already the last backup of the
     *         {@linkplain #getChainLength() chain}
     */
    public RestoreContext nextLink(BackupRecord next) {
        if (chainIndex + 1 >= chainLength) {
            throw new IllegalStateException("Backup " + (chainIndex + 1) + " is the last of a chain of "
                    + chainLength + "; set the chain's length on the first backup's context");
        }
        RestoreContext link = new RestoreContext(next, workDir, progress, cancelled, anchor);
        link.chainIndex = chainIndex + 1;
        link.chainLength = chainLength;
        link.continueOnError = continueOnError;
        link.targetOverride = targetOverride;
        link.dryRun = dryRun;
        return link;
    }

    public boolean isContinueOnError() {
        return continueOnError;
    }

    public RestoreContext setContinueOnError(boolean continueOnError) {
        this.continueOnError = continueOnError;
        return this;
    }

    public String getTargetOverride() {
        return targetOverride;
    }

    /** Restores elsewhere — a staging database, a scratch folder — instead of over the original. */
    public RestoreContext setTargetOverride(String targetOverride) {
        this.targetOverride = targetOverride;
        return this;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public RestoreContext setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
        return this;
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void checkCancelled() throws InterruptedException {
        if (cancelled.get()) {
            throw new InterruptedException("Restore cancelled");
        }
    }

    public void report(BackupPhase phase, String detail) {
        progress.report(record != null ? record.getJobName() : "restore", phase, detail);
    }

    public void report(BackupPhase phase, String detail, long processed, long total) {
        progress.report(record != null ? record.getJobName() : "restore", phase, detail, processed, total);
    }

    /** Reports a step a user interface can word in its own language; see {@link ProgressStep}. */
    public void report(BackupPhase phase, ProgressMessage message) {
        progress.report(record != null ? record.getJobName() : "restore", phase, message);
    }

    /** Reports a step a user interface can word in its own language; see {@link ProgressStep}. */
    public void report(BackupPhase phase, ProgressMessage message, long processed, long total) {
        progress.report(record != null ? record.getJobName() : "restore", phase, message, processed, total);
    }
}
