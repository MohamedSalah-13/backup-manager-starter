package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import javafx.application.Platform;
import javafx.beans.value.ObservableValue;
import javafx.collections.ListChangeListener;
import javafx.concurrent.Task;
import javafx.scene.Scene;
import javafx.scene.control.TableCell;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The JavaFX bridge on a real JavaFX platform: Monocle's headless one, so it runs without a
 * screen. Each test waits for what a person would see, never for a fixed time.
 */
@Timeout(60)
class FxBackupServiceTest {

    private static final String JOB = "erp";
    /** The texts these tests compare, whatever the language of the machine running them. */
    static final BackupMessages ENGLISH = BackupMessages.forLocale(Locale.ENGLISH);

    @TempDir
    Path temp;

    private GatedSource source;
    private BackupManager manager;
    private FxBackupService service;
    /** Whether each change to a property the UI binds to happened on the FX thread. */
    private final List<String> offFxThread = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void startFx() {
        try {
            Platform.startup(() -> { });
        } catch (IllegalStateException alreadyRunning) {
            // Started by an earlier test class in this JVM.
        }
        Platform.setImplicitExit(false);
    }

    @BeforeEach
    void setUp() throws Exception {
        source = new GatedSource();
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder(JOB)
                        .source(source)
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .maxRetries(0)
                        .build())
                .build();
        service = onFx(() -> new FxBackupService(manager, ENGLISH));
        onFx(() -> {
            watch("running", service.runningProperty());
            watch("statusMessage", service.statusMessageProperty());
            watch("progress", service.progressProperty());
            watch("currentJob", service.currentJobProperty());
            service.getHistory().addListener((ListChangeListener<BackupRecord>) change -> {
                if (!Platform.isFxApplicationThread()) {
                    offFxThread.add("history on " + Thread.currentThread().getName());
                }
            });
            return null;
        });
    }

    @AfterEach
    void tearDown() {
        if (source != null) {
            source.release();
        }
        if (manager != null) {
            manager.close();
        }
    }

    @Test
    void aBackupEndsInTheHistoryWithEveryChangeMadeOnTheFxThread() throws Exception {
        Outcome outcome = backup();

        BackupRecord record = outcome.succeeded.get(20, TimeUnit.SECONDS);
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        waitFor(() -> onFx(() -> !service.runningProperty().get()));
        assertThat(onFx(() -> service.getHistory().stream().map(BackupRecord::getId).toList()))
                .contains(record.getId());
        assertThat(onFx(() -> service.statusMessageProperty().get())).isEqualTo("Backup complete");
        assertThat(outcome.failed).isNotDone();
        assertThat(offFxThread).isEmpty();
    }

    @Test
    void aFailedBackupGoesToTheFailureHandlerNotTheSuccessOne() throws Exception {
        // The engine records a failure instead of throwing it, so the task itself succeeds.
        source.failWith = "the disk is full";
        Outcome outcome = backup();

        Throwable error = outcome.failed.get(20, TimeUnit.SECONDS);
        assertThat(error).hasMessageContaining("the disk is full");
        waitFor(() -> onFx(() -> !service.runningProperty().get()));
        assertThat(outcome.succeeded).isNotDone();
        assertThat(onFx(() -> service.statusMessageProperty().get()))
                .startsWith("Backup failed: ").contains("the disk is full");
        assertThat(offFxThread).isEmpty();
    }

    @Test
    void cancellingThroughTheServiceEndsAsCancelledWithNeitherHandler() throws Exception {
        source.hold();
        Outcome outcome = backup();
        source.awaitDump();

        onFx(() -> {
            service.cancel(JOB);
            return null;
        });

        waitFor(() -> onFx(() -> !service.runningProperty().get()));
        assertThat(onFx(() -> service.statusMessageProperty().get())).isEqualTo("Backup cancelled");
        assertThat(manager.history(JOB).get(0).getStatus()).isEqualTo(BackupStatus.CANCELLED);
        assertThat(outcome.succeeded).isNotDone();
        assertThat(outcome.failed).isNotDone();
    }

    @Test
    void cancellingTheReturnedTaskStopsTheBackupItself() throws Exception {
        // The source is deaf to interrupts, as a socket read is: only the job's cancel stops it.
        source.hold();
        Task<BackupRecord> task = backup().task;
        source.awaitDump();

        onFx(() -> task.cancel());

        waitFor(() -> !manager.isRunning(JOB));
        assertThat(manager.history(JOB).get(0).getStatus()).isEqualTo(BackupStatus.CANCELLED);
        waitFor(() -> onFx(() -> !service.runningProperty().get()));
        // Nothing is left holding the job, so the next backup starts at once.
        source.release();
        assertThat(backup().succeeded.get(20, TimeUnit.SECONDS).getStatus()).isEqualTo(BackupStatus.SUCCESS);
    }

    @Test
    void aTaskCancelledBeforeItsThreadGetsGoingStillLeavesTheServiceIdle() throws Exception {
        // Cancelled in the same FX turn that started it, so its thread may never reach call().
        // Whichever way that race goes, nothing may be left marked as running; it is run a
        // number of times so that both ways are seen.
        for (int i = 0; i < 25; i++) {
            onFx(() -> service.backup(JOB).cancel());

            waitFor(() -> onFx(() -> !service.runningProperty().get()));
            waitFor(() -> !manager.isRunning(JOB));
        }
    }

    @Test
    void runningStaysTrueUntilTheLastOperationEnds() throws Exception {
        BackupRecord first = backup().succeeded.get(20, TimeUnit.SECONDS);
        source.hold();
        Outcome second = backup();
        source.awaitDump();

        CompletableFuture<Boolean> verified = new CompletableFuture<>();
        onFx(() -> service.verify(first.getId(), verified::complete));
        assertThat(verified.get(20, TimeUnit.SECONDS)).isTrue();

        assertThat(onFx(() -> service.runningProperty().get()))
                .as("the backup is still running after the verify ended").isTrue();
        source.release();
        second.succeeded.get(20, TimeUnit.SECONDS);
        waitFor(() -> onFx(() -> !service.runningProperty().get()));
    }

    @Test
    void aVerifyAndARestoreSayHowTheyEnded() throws Exception {
        BackupRecord record = backup().succeeded.get(20, TimeUnit.SECONDS);

        CompletableFuture<Boolean> verified = new CompletableFuture<>();
        onFx(() -> service.verify(record.getId(), verified::complete));
        assertThat(verified.get(20, TimeUnit.SECONDS)).isTrue();
        waitFor(() -> onFx(() -> "The backup verified successfully".equals(service.statusMessageProperty().get())));

        CompletableFuture<Void> restored = new CompletableFuture<>();
        onFx(() -> service.restore(record.getId(), new RestoreEngine.RestoreOptions(),
                () -> restored.complete(null), restored::completeExceptionally));
        restored.get(20, TimeUnit.SECONDS);
        assertThat(source.restored).hasValue("hello");
        waitFor(() -> onFx(() -> "Restore complete".equals(service.statusMessageProperty().get())));
        assertThat(offFxThread).isEmpty();
    }

    @Test
    void theHistoryFollowsRunsTheServiceDidNotStart() throws Exception {
        // A scheduled run, or another part of the application, uses the manager directly.
        BackupRecord record = manager.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
        waitFor(() -> onFx(() -> service.getHistory().stream().anyMatch(r -> r.getId().equals(record.getId()))));

        manager.deleteBackup(record.getId());
        waitFor(() -> onFx(() -> service.getHistory().stream().noneMatch(r -> r.getId().equals(record.getId()))));
        assertThat(offFxThread).isEmpty();
    }

    @Test
    void aRunOfOneJobLeavesTheOtherJobsInTheHistory() throws Exception {
        // "All jobs" in the history pane is this list unfiltered: a run that reloaded it with
        // its own job's backups alone hid every other job's until the user pressed Refresh.
        manager.registerJob(BackupJob.builder("crm")
                .source(new GatedSource())
                .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                .maxRetries(0)
                .build());
        BackupRecord other = manager.backupNow("crm", BackupType.FULL, ProgressCallback.NOOP);
        BackupRecord first = manager.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
        onFx(() -> {
            service.refreshHistory();
            return null;
        });
        waitFor(() -> historyIds().containsAll(List.of(other.getId(), first.getId())));

        // Artifact names carry whole seconds, so the same job's next backup waits for the next one.
        Thread.sleep(1100);
        // As a schedule would: straight through the manager, which the service only listens to.
        BackupRecord second = manager.backupNow(JOB, BackupType.FULL, ProgressCallback.NOOP);
        waitFor(() -> historyIds().contains(second.getId()));

        assertThat(historyIds())
                .containsExactlyInAnyOrder(second.getId(), first.getId(), other.getId())
                .as("newest first, as the catalog lists them").startsWith(second.getId());
        assertThat(offFxThread).isEmpty();
    }

    @Test
    void thePanesBuildAndTheHistoryTableShowsTheBackups() throws Exception {
        BackupRecord record = backup().succeeded.get(20, TimeUnit.SECONDS);

        BackupHistoryPane history = onFx(() -> {
            BackupHistoryPane pane = new BackupHistoryPane(service);
            Stage stage = new Stage();
            stage.setScene(new Scene(new VBox(pane, new BackupDashboardPane(manager, ENGLISH),
                    new ScheduleEditorPane(Schedule.manual(), ENGLISH)), 1000, 800));
            stage.show();
            service.refreshHistory();
            return pane;
        });

        waitFor(() -> onFx(() -> history.getTable().getItems().stream().anyMatch(r -> r.getId().equals(record.getId()))));
    }

    @Test
    void aRestoreTestShowsOnItsBackupInTheHistoryWhoeverRanIt() throws Exception {
        BackupRecord record = backup().succeeded.get(20, TimeUnit.SECONDS);
        BackupHistoryPane history = onFx(() -> {
            BackupHistoryPane pane = new BackupHistoryPane(service);
            Stage stage = new Stage();
            stage.setScene(new Scene(pane, 1500, 500));
            stage.show();
            return pane;
        });
        waitFor(() -> onFx(() -> history.getTable().getItems().stream().anyMatch(r -> r.getId().equals(record.getId()))));
        assertThat(onFx(() -> history.getTable().getColumns().stream().map(c -> c.getText()).toList()))
                .contains("Restore test");

        // Tested by the manager directly, as its schedule does.
        manager.testRestore(record.getId(), RestoreTest.Method.READ, ProgressCallback.NOOP);
        waitFor(() -> onFx(() -> cellTexts(history).stream().anyMatch(text -> text.startsWith("Passed "))));

        // And through the pane's service, this time failing.
        source.refuseRestore = "the payload is unreadable";
        CompletableFuture<Boolean> verified = new CompletableFuture<>();
        onFx(() -> service.verify(record.getId(), verified::complete));
        assertThat(verified.get(20, TimeUnit.SECONDS)).isFalse();
        waitFor(() -> onFx(() -> cellTexts(history).stream().anyMatch(text -> text.startsWith("Failed "))));
        RestoreTest shown = onFx(() -> history.getTable().getItems().stream()
                .filter(r -> r.getId().equals(record.getId())).findFirst().orElseThrow().getRestoreTest());
        assertThat(shown.passed()).isFalse();
        assertThat(shown.error()).contains("the payload is unreadable");
        assertThat(offFxThread).isEmpty();
    }

    private static List<String> cellTexts(BackupHistoryPane pane) {
        pane.getTable().layout();
        return pane.getTable().lookupAll(".table-cell").stream()
                .filter(node -> node instanceof TableCell<?, ?>)
                .map(node -> ((TableCell<?, ?>) node).getText())
                .filter(text -> text != null)
                .toList();
    }

    // ---------------------------------------------------------------- helpers

    private Outcome backup() throws Exception {
        Outcome outcome = new Outcome();
        outcome.task = onFx(() -> service.backup(JOB, null, outcome.succeeded::complete, outcome.failed::complete));
        return outcome;
    }

    private List<String> historyIds() throws Exception {
        return onFx(() -> service.getHistory().stream().map(BackupRecord::getId).toList());
    }

    private static final class Outcome {
        final CompletableFuture<BackupRecord> succeeded = new CompletableFuture<>();
        final CompletableFuture<Throwable> failed = new CompletableFuture<>();
        Task<BackupRecord> task;
    }

    private void watch(String name, ObservableValue<?> property) {
        property.addListener((observable, before, after) -> {
            if (!Platform.isFxApplicationThread()) {
                offFxThread.add(name + " on " + Thread.currentThread().getName());
            }
        });
    }

    private static <T> T onFx(Callable<T> action) throws Exception {
        if (Platform.isFxApplicationThread()) {
            return action.call();
        }
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(action.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return result.get(20, TimeUnit.SECONDS);
    }

    private interface Check {
        boolean holds() throws Exception;
    }

    private static void waitFor(Check check) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!check.holds()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Still not true after 20 seconds");
            }
            Thread.sleep(20);
        }
    }

    /** A source that can fail, or wait mid-dump until released or cancelled. */
    static final class GatedSource implements BackupSource {

        volatile String failWith;
        volatile String refuseRestore;
        final AtomicReference<String> restored = new AtomicReference<>();
        private volatile CountDownLatch gate;
        private final Semaphore dumping = new Semaphore(0);

        void hold() {
            gate = new CountDownLatch(1);
        }

        void release() {
            CountDownLatch current = gate;
            if (current != null) {
                current.countDown();
            }
            gate = null;
        }

        void awaitDump() throws InterruptedException {
            assertThat(dumping.tryAcquire(20, TimeUnit.SECONDS)).as("the dump started").isTrue();
        }

        @Override
        public String type() {
            return "gated";
        }

        @Override
        public void dump(BackupContext ctx, OutputStream out) throws Exception {
            dumping.release();
            if (failWith != null) {
                throw new IOException(failWith);
            }
            CountDownLatch current = gate;
            while (current != null && current.getCount() > 0) {
                try {
                    current.await(10, TimeUnit.MILLISECONDS);
                } catch (InterruptedException deaf) {
                    // Like a blocking socket read: an interrupt does not end it.
                }
                ctx.checkCancelled();
            }
            out.write("hello".getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) throws Exception {
            restored.set(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (refuseRestore != null) {
                throw new IOException(refuseRestore);
            }
        }
    }
}
