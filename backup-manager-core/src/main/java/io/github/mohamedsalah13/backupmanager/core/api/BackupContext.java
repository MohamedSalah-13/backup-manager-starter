package io.github.mohamedsalah13.backupmanager.core.api;

import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Everything a {@link BackupSource} needs while producing a dump: which job is running,
 * whether the run is incremental, where scratch files may go, and how to report progress
 * and notice cancellation.
 */
public final class BackupContext {

    private final String jobName;
    private final BackupType type;
    private final Path workDir;
    private final ProgressCallback progress;
    private final AtomicBoolean cancelled;
    private final BackupRecord baseRecord;
    private final Instant startedAt = Instant.now();
    private final Map<String, String> producedAttributes = new LinkedHashMap<>();
    private final List<Runnable> cancelActions = new ArrayList<>();
    private boolean cancelActionsFired;

    public BackupContext(String jobName, BackupType type, Path workDir,
                         ProgressCallback progress, AtomicBoolean cancelled, BackupRecord baseRecord) {
        this.jobName = jobName;
        this.type = type != null ? type : BackupType.FULL;
        this.workDir = workDir;
        this.progress = progress != null ? progress : ProgressCallback.NOOP;
        this.cancelled = cancelled != null ? cancelled : new AtomicBoolean(false);
        this.baseRecord = baseRecord;
    }

    public String getJobName() {
        return jobName;
    }

    public BackupType getType() {
        return type;
    }

    /** Scratch directory owned by this run; the engine deletes it afterwards. */
    public Path getWorkDir() {
        return workDir;
    }

    public ProgressCallback getProgress() {
        return progress;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    /**
     * The backup this run builds on. Present only for incremental and differential runs;
     * a source that cannot find it should fall back to a full dump.
     */
    public Optional<BackupRecord> getBaseRecord() {
        return Optional.ofNullable(baseRecord);
    }

    /** Timestamp an incremental source should compare file modification times against. */
    public Optional<Instant> getChangesSince() {
        return getBaseRecord().map(BackupRecord::getStartedAt);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    /**
     * Long-running sources should call this between units of work.
     *
     * @throws InterruptedException when the run was cancelled
     */
    public void checkCancelled() throws InterruptedException {
        if (cancelled.get()) {
            throw new InterruptedException("Backup cancelled: " + jobName);
        }
    }

    /**
     * Registers something to run, from another thread, as soon as this run is cancelled or
     * overruns its job's timeout.
     *
     * <p>Checking {@link #isCancelled()} between units of work is enough while the work moves.
     * It is not enough when the source is blocked inside one call: a query waiting on a locked
     * table, an external tool that has stopped writing. The action is what frees it, by closing
     * the connection or killing the process, so the blocked call fails and the run can end.
     *
     * <p>The action must be quick and must not wait for the source. If the run is already
     * cancelled it runs at once, on the calling thread. Close the returned registration when the
     * resource is released, so the action cannot fire on something that no longer belongs to
     * this run, such as a connection already handed back to a pool.
     */
    public CancelRegistration onCancel(Runnable action) {
        synchronized (cancelActions) {
            if (!cancelActionsFired) {
                cancelActions.add(action);
                return () -> {
                    synchronized (cancelActions) {
                        cancelActions.remove(action);
                    }
                };
            }
        }
        runQuietly(action);
        return () -> {
        };
    }

    /**
     * Runs every registered cancel action, once. Called by the engine when the run is stopped;
     * sources have no reason to call it.
     */
    public void fireCancelActions() {
        List<Runnable> actions;
        synchronized (cancelActions) {
            if (cancelActionsFired) {
                return;
            }
            cancelActionsFired = true;
            actions = List.copyOf(cancelActions);
            cancelActions.clear();
        }
        actions.forEach(BackupContext::runQuietly);
    }

    private static void runQuietly(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            // Freeing a blocked source is best effort; the run is ending either way.
            org.slf4j.LoggerFactory.getLogger(BackupContext.class)
                    .debug("A cancel action failed: {}", e.toString());
        }
    }

    /** Undoes an {@link #onCancel} registration. */
    @FunctionalInterface
    public interface CancelRegistration extends AutoCloseable {
        @Override
        void close();
    }

    public void report(BackupPhase phase, String detail) {
        progress.report(jobName, phase, detail);
    }

    public void report(BackupPhase phase, String detail, long processed, long total) {
        progress.report(jobName, phase, detail, processed, total);
    }

    /** Reports a step a user interface can word in its own language; see {@link ProgressStep}. */
    public void report(BackupPhase phase, ProgressMessage message) {
        progress.report(jobName, phase, message);
    }

    /** Reports a step a user interface can word in its own language; see {@link ProgressStep}. */
    public void report(BackupPhase phase, ProgressMessage message, long processed, long total) {
        progress.report(jobName, phase, message, processed, total);
    }

    /**
     * Records source-specific metadata on the resulting {@link BackupRecord} — the server
     * version, the table count, a watermark for the next incremental run.
     */
    public void putAttribute(String key, String value) {
        producedAttributes.put(key, value);
    }

    public Map<String, String> getProducedAttributes() {
        return producedAttributes;
    }
}
