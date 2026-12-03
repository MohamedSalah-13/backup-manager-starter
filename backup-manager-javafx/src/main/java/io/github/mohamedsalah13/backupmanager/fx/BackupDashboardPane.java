package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * At-a-glance panel showing each job's last result, next run and total size.
 *
 * <p>Refreshes on a timer so a scheduled backup that runs while the window is open shows
 * up without the user pressing anything. The timeline stops when the pane leaves the scene
 * graph, so a closed window does not keep a timer alive.
 *
 * <p>Its texts, dates and sizes are in the language of its {@link BackupMessages}, laid out
 * right to left for a language written that way.
 */
public class BackupDashboardPane extends VBox {

    private static final Duration DEFAULT_REFRESH = Duration.seconds(15);

    private final BackupManager manager;
    private final BackupMessages messages;
    private final GridPane grid = new GridPane();
    private final Timeline refreshTimer;

    /** A dashboard in the machine's language; see {@link BackupMessages#forDefaultLocale()}. */
    public BackupDashboardPane(BackupManager manager) {
        this(manager, DEFAULT_REFRESH, BackupMessages.forDefaultLocale());
    }

    public BackupDashboardPane(BackupManager manager, BackupMessages messages) {
        this(manager, DEFAULT_REFRESH, messages);
    }

    public BackupDashboardPane(BackupManager manager, Duration refreshInterval) {
        this(manager, refreshInterval, BackupMessages.forDefaultLocale());
    }

    public BackupDashboardPane(BackupManager manager, Duration refreshInterval, BackupMessages messages) {
        this.manager = manager;
        this.messages = messages;

        messages.orient(this);
        setSpacing(10);
        setPadding(new Insets(12));
        grid.setHgap(16);
        grid.setVgap(6);

        getChildren().add(new TitledPane(messages.text("dashboard.title"), grid));

        refresh();

        refreshTimer = new Timeline(new KeyFrame(refreshInterval, e -> refresh()));
        refreshTimer.setCycleCount(Animation.INDEFINITE);
        refreshTimer.play();

        // Without this the timer would hold a reference to a pane nobody can see any more.
        sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene == null) {
                refreshTimer.stop();
            } else if (refreshTimer.getStatus() != Animation.Status.RUNNING) {
                refreshTimer.play();
            }
        });
    }

    /** Rebuilds the grid from the manager's current state. */
    public void refresh() {
        grid.getChildren().clear();

        int row = 0;
        grid.add(header("dashboard.job"), 0, row);
        grid.add(header("dashboard.lastRun"), 1, row);
        grid.add(header("dashboard.result"), 2, row);
        grid.add(header("dashboard.nextRun"), 3, row);
        grid.add(header("dashboard.backups"), 4, row);
        row++;

        var statuses = manager.status();
        if (statuses.isEmpty()) {
            grid.add(new Label(messages.text("dashboard.noJobs")), 0, row, 5, 1);
            return;
        }

        for (var entry : statuses.entrySet()) {
            var status = entry.getValue();

            Label name = new Label(status.jobName());
            if (!status.enabled()) {
                name.setStyle("-fx-text-fill: #6e7781;");
                name.setText(messages.text("dashboard.disabled", status.jobName()));
            }

            grid.add(name, 0, row);
            grid.add(new Label(status.lastRun() != null
                    ? messages.dateTimeToMinute(status.lastRun())
                    : messages.text("dashboard.never")), 1, row);
            grid.add(resultLabel(status.lastStatus(), status.running()), 2, row);
            grid.add(new Label(status.nextRun() != null
                    ? messages.dateTimeToMinute(status.nextRun())
                    : messages.text("dashboard.manual")), 3, row);
            grid.add(new Label(messages.text("dashboard.count", status.totalBackups())), 4, row);
            row++;
        }

        long totalSize = manager.allHistory().stream()
                .filter(r -> r.getStatus().isRestorable())
                .mapToLong(r -> r.getStoredSize())
                .sum();
        Label footer = new Label(messages.text("dashboard.totalStored", messages.size(totalSize)));
        footer.setStyle("-fx-font-style: italic; -fx-text-fill: #57606a;");
        grid.add(footer, 0, row, 5, 1);
    }

    private Label header(String key) {
        Label label = new Label(messages.text(key));
        label.setStyle("-fx-font-weight: bold;");
        return label;
    }

    private Label resultLabel(BackupStatus status, boolean running) {
        if (running) {
            Label label = new Label(messages.text("dashboard.running"));
            label.setStyle("-fx-text-fill: #0969da; -fx-font-weight: bold;");
            return label;
        }
        if (status == null) {
            Label label = new Label(messages.text("dashboard.noBackupYet"));
            // Never having run is a real problem, not a neutral state.
            label.setStyle("-fx-text-fill: #cf222e;");
            return label;
        }
        Label label = new Label(messages.status(status));
        label.setStyle(switch (status) {
            case SUCCESS -> "-fx-text-fill: #1a7f37; -fx-font-weight: bold;";
            case PARTIAL -> "-fx-text-fill: #9a6700; -fx-font-weight: bold;";
            case FAILED -> "-fx-text-fill: #cf222e; -fx-font-weight: bold;";
            default -> "-fx-text-fill: #6e7781;";
        });
        return label;
    }

    /** Stops the refresh timer. Call this if the pane is discarded without leaving a scene. */
    public void stopRefreshing() {
        refreshTimer.stop();
    }
}
