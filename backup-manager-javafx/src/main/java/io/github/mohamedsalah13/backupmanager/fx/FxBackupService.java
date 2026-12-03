package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupListener;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupProgress;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyDoubleProperty;
import javafx.beans.property.ReadOnlyDoubleWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Bridges {@link BackupManager} to JavaFX.
 *
 * <p>The engine reports progress from whatever thread is doing the work, and touching a
 * JavaFX property from there throws. Everything this class exposes is therefore published
 * through {@link Platform#runLater}, so a controller can bind to these properties directly
 * without thinking about threads at all.
 */
public class FxBackupService {

    /** The catalog's order, which a job's reload keeps. */
    private static final Comparator<BackupRecord> NEWEST_FIRST =
            Comparator.comparing(BackupRecord::getStartedAt).reversed();

    private final BackupManager manager;
    private final BackupMessages messages;

    private final ReadOnlyBooleanWrapper running = new ReadOnlyBooleanWrapper(false);
    private final ReadOnlyStringWrapper statusMessage = new ReadOnlyStringWrapper();
    private final ReadOnlyStringWrapper currentJob = new ReadOnlyStringWrapper("");
    private final ReadOnlyDoubleWrapper progress = new ReadOnlyDoubleWrapper(0);
    private final ObservableList<BackupRecord> history = FXCollections.observableArrayList();
    /** Operations started here and not yet ended. Touched on the FX thread only. */
    private int inFlight;

    /** A service in the machine's language; see {@link BackupMessages#forDefaultLocale()}. */
    public FxBackupService(BackupManager manager) {
        this(manager, BackupMessages.forDefaultLocale());
    }

    /**
     * A service whose status line, and the panes built on it, use {@code messages}: their
     * language, and right to left for a language written that way.
     */
    public FxBackupService(BackupManager manager, BackupMessages messages) {
        this.manager = manager;
        this.messages = messages;
        statusMessage.set(messages.text("service.idle"));
        manager.addListener(new UiListener());
    }

    public BackupManager getManager() {
        return manager;
    }

    /** The language of this service, which the panes built on it use too. */
    public BackupMessages getMessages() {
        return messages;
    }

    // ------------------------------------------------------------- properties

    /** True while any backup or restore started through this service is in flight. */
    public ReadOnlyBooleanProperty runningProperty() {
        return running.getReadOnlyProperty();
    }

    /** Human-readable description of the current step, for a status bar. */
    public ReadOnlyStringProperty statusMessageProperty() {
        return statusMessage.getReadOnlyProperty();
    }

    public ReadOnlyStringProperty currentJobProperty() {
        return currentJob.getReadOnlyProperty();
    }

    /**
     * Completion in {@code [0,1]}, or {@link javafx.scene.control.ProgressIndicator#INDETERMINATE_PROGRESS}
     * when the total is unknown — which it usually is for a database dump.
     */
    public ReadOnlyDoubleProperty progressProperty() {
        return progress.getReadOnlyProperty();
    }

    /** Live backup history, safe to bind straight to a {@code TableView}. */
    public ObservableList<BackupRecord> getHistory() {
        return history;
    }

    // ---------------------------------------------------------------- actions

    /**
     * Runs a backup on a background thread.
     *
     * <p>{@code onSuccess} receives a backup that can be restored, {@code onFailure} the reason
     * one failed. A cancelled backup calls neither. All three run on the FX thread.
     *
     * @return the task, so a caller can bind to it or cancel it; it is already started.
     *         Cancelling it cancels the job, which stops at its next checkpoint.
     */
    public Task<BackupRecord> backup(String jobName, BackupType type,
                                     Consumer<BackupRecord> onSuccess,
                                     Consumer<Throwable> onFailure) {
        Task<BackupRecord> task = new Operation<>() {
            @Override
            protected BackupRecord work() {
                return manager.backupNow(jobName, type, progressFor(this));
            }

            /**
             * Cancels the job instead of interrupting this thread. An interrupt does not end a
             * dump blocked reading a socket, and can close a file the catalog is writing.
             */
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                if (isDone()) {
                    // This run is over, and the job may be running again for someone else.
                    return false;
                }
                manager.cancel(jobName);
                return super.cancel(false);
            }
        };

        task.setOnSucceeded(e -> {
            // The engine records a failed or cancelled run and returns it rather than throwing.
            BackupRecord record = task.getValue();
            refreshHistory(jobName);
            switch (record.getStatus()) {
                case FAILED -> {
                    String reason = record.getErrorMessage() != null
                            ? record.getErrorMessage() : messages.text("service.unknownError");
                    statusMessage.set(messages.text("service.backupFailed", reason));
                    if (onFailure != null) {
                        onFailure.accept(new BackupException(reason, null, jobName));
                    }
                }
                case CANCELLED -> statusMessage.set(messages.text("service.backupCancelled"));
                default -> {
                    statusMessage.set(messages.text(record.getStatus() == BackupStatus.PARTIAL
                            ? "service.backupPartial" : "service.backupComplete"));
                    if (onSuccess != null) {
                        onSuccess.accept(record);
                    }
                }
            }
        });
        task.setOnFailed(e -> {
            statusMessage.set(messages.text("service.backupFailed", describe(task.getException())));
            if (onFailure != null) {
                onFailure.accept(task.getException());
            }
        });
        task.setOnCancelled(e -> statusMessage.set(messages.text("service.backupCancelled")));

        start(jobName, messages.text("service.startingBackup"));
        runInBackground(task, "backup-" + jobName);
        return task;
    }

    public Task<BackupRecord> backup(String jobName) {
        return backup(jobName, null, null, null);
    }

    /**
     * Restores a backup on a background thread.
     *
     * <p>A restore overwrites live data, so a UI should confirm with the user before
     * calling this — the service deliberately does not ask on its behalf.
     */
    public Task<Void> restore(String recordId, RestoreEngine.RestoreOptions options,
                              Runnable onSuccess, Consumer<Throwable> onFailure) {
        Task<Void> task = new Operation<>() {
            @Override
            protected Void work() {
                manager.restore(recordId, options != null
                        ? options : new RestoreEngine.RestoreOptions(), progressFor(this));
                return null;
            }
        };

        task.setOnSucceeded(e -> {
            statusMessage.set(messages.text("service.restoreComplete"));
            if (onSuccess != null) {
                onSuccess.run();
            }
        });
        task.setOnFailed(e -> {
            statusMessage.set(messages.text("service.restoreFailed", describe(task.getException())));
            if (onFailure != null) {
                onFailure.accept(task.getException());
            }
        });

        start("", messages.text("service.startingRestore"));
        runInBackground(task, "restore-" + recordId);
        return task;
    }

    /**
     * Reads a backup end to end without writing anything, to prove it is intact. The result is
     * kept on the backup, and the history shows it once the test ends.
     */
    public Task<Boolean> verify(String recordId, Consumer<Boolean> onResult) {
        Task<Boolean> task = new Operation<>() {
            @Override
            protected Boolean work() {
                return manager.testRestore(recordId, progressFor(this));
            }
        };
        task.setOnSucceeded(e -> {
            statusMessage.set(messages.text(Boolean.TRUE.equals(task.getValue())
                    ? "service.verified" : "service.notVerified"));
            if (onResult != null) {
                onResult.accept(task.getValue());
            }
        });
        task.setOnFailed(e -> {
            statusMessage.set(messages.text("service.verifyFailed", describe(task.getException())));
            if (onResult != null) {
                onResult.accept(false);
            }
        });

        start("", messages.text("service.verifying"));
        runInBackground(task, "verify-" + recordId);
        return task;
    }

    /** Asks a running job to stop at the next checkpoint. */
    public void cancel(String jobName) {
        manager.cancel(jobName);
        runOnFxThread(() -> statusMessage.set(messages.text("service.cancelling")));
    }

    /**
     * Reloads one job's backups in the history list from the catalog, and leaves every other
     * job's as they are: the list holds all jobs, and a pane filters it. With no job, reloads
     * the whole list. Safe to call from any thread.
     */
    public void refreshHistory(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            refreshHistory();
            return;
        }
        List<BackupRecord> records = manager.history(jobName);
        runOnFxThread(() -> {
            List<BackupRecord> merged = new ArrayList<>(history.size() + records.size());
            for (BackupRecord record : history) {
                if (!jobName.equals(record.getJobName())) {
                    merged.add(record);
                }
            }
            merged.addAll(records);
            merged.sort(NEWEST_FIRST);
            history.setAll(merged);
        });
    }

    /** Reloads the whole history list from the catalog. Safe to call from any thread. */
    public void refreshHistory() {
        List<BackupRecord> records = manager.allHistory();
        runOnFxThread(() -> history.setAll(records));
    }

    // ---------------------------------------------------------------- helpers

    private void publish(BackupProgress p) {
        currentJob.set(p.jobName() != null ? p.jobName() : "");
        statusMessage.set(messages.progress(p));
        progress.set(p.isIndeterminate()
                ? javafx.scene.control.ProgressIndicator.INDETERMINATE_PROGRESS
                : p.fraction());
    }

    /**
     * Progress from the engine's thread, shown on the FX thread. Once the task has ended its
     * own outcome is on screen, and a late step from a job winding down must not replace it.
     */
    private ProgressCallback progressFor(Task<?> task) {
        return p -> Platform.runLater(() -> {
            if (!task.isDone()) {
                publish(p);
            }
        });
    }

    private void start(String jobName, String message) {
        runOnFxThread(() -> {
            inFlight++;
            running.set(true);
            currentJob.set(jobName);
            statusMessage.set(message);
            progress.set(javafx.scene.control.ProgressIndicator.INDETERMINATE_PROGRESS);
        });
    }

    /** Ends one operation; {@link #runningProperty()} turns false when the last one ends. */
    private void finish() {
        runOnFxThread(() -> {
            inFlight = Math.max(0, inFlight - 1);
            if (inFlight == 0) {
                running.set(false);
                progress.set(0);
            }
        });
    }

    private static void runInBackground(Task<?> task, String threadName) {
        Thread thread = new Thread(task, threadName);
        // Daemon: a backup in progress must not stop the window from closing.
        thread.setDaemon(true);
        thread.start();
    }

    /** Runs now when already on the FX thread, avoiding a pointless frame of latency. */
    private static void runOnFxThread(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private String describe(Throwable t) {
        if (t == null) {
            return messages.text("service.unknownError");
        }
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage() != null ? root.getMessage() : root.getClass().getSimpleName();
    }

    /**
     * A task that counts as running from {@link #start} until its work has ended. A cancelled
     * task is done at once, but the work it started goes on to its next checkpoint, so the
     * count drops when {@code call} returns; or on the cancel itself, when the thread never got
     * as far as {@code call}.
     */
    private abstract class Operation<T> extends Task<T> {

        private final AtomicBoolean ended = new AtomicBoolean();
        private volatile boolean started;

        /** The operation itself, on the background thread. */
        protected abstract T work() throws Exception;

        @Override
        protected final T call() throws Exception {
            started = true;
            try {
                return work();
            } finally {
                end();
            }
        }

        @Override
        protected void cancelled() {
            if (!started) {
                end();
            }
        }

        private void end() {
            if (ended.compareAndSet(false, true)) {
                finish();
            }
        }
    }

    /** Keeps the history table current when a scheduled run finishes on its own. */
    private final class UiListener implements BackupListener {

        @Override
        public void onCompleted(BackupRecord record) {
            refreshHistory(record.getJobName());
        }

        @Override
        public void onFailed(BackupRecord record, Throwable error) {
            refreshHistory(record.getJobName());
        }

        @Override
        public void onDeleted(BackupRecord record, String reason) {
            runOnFxThread(() -> history.removeIf(r -> r.getId().equals(record.getId())));
        }

        /** Shows the result on its backup, whether the test was asked for here or ran on its own. */
        @Override
        public void onRestoreTested(BackupRecord record, RestoreTest result) {
            runOnFxThread(() -> history.replaceAll(r -> r.getId().equals(record.getId()) ? record : r));
        }
    }
}
