package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import javafx.beans.binding.Bindings;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Drop-in pane listing every backup with buttons to run, restore, verify and delete.
 *
 * <pre>{@code
 * FxBackupService service = new FxBackupService(manager);
 * tab.setContent(new BackupHistoryPane(service));
 * }</pre>
 *
 * <p>Restore and delete both ask for confirmation first, and the restore dialog names the
 * exact backup and target — these are the two actions a mis-click cannot be taken back.
 *
 * <p>The pane and its dialogs are in the language of the service's {@link BackupMessages},
 * laid out right to left for a language written that way. The date, size and duration columns
 * sort by value, whatever their text looks like in that language.
 */
public class BackupHistoryPane extends BorderPane {

    private final FxBackupService service;
    private final BackupMessages messages;
    private final TableView<BackupRecord> table = new TableView<>();
    private final FilteredList<BackupRecord> filtered;
    private final ComboBox<String> jobFilter = new ComboBox<>();
    private final Label statusLabel = new Label();
    private final ProgressBar progressBar = new ProgressBar();

    public BackupHistoryPane(FxBackupService service) {
        this.service = service;
        this.messages = service.getMessages();
        this.filtered = new FilteredList<>(service.getHistory(), r -> true);

        messages.orient(this);
        setTop(buildToolBar());
        setCenter(buildTable());
        setBottom(buildStatusBar());
        setPadding(new Insets(8));

        service.refreshHistory();
        refreshJobFilter();
    }

    private ToolBar buildToolBar() {
        Button runButton = new Button(messages.text("history.backUpNow"));
        runButton.setOnAction(e -> runSelectedJob());
        runButton.disableProperty().bind(service.runningProperty());

        Button restoreButton = new Button(messages.text("history.restore"));
        restoreButton.setOnAction(e -> restoreSelected());

        Button verifyButton = new Button(messages.text("history.verify"));
        verifyButton.setOnAction(e -> verifySelected());

        Button deleteButton = new Button(messages.text("history.delete"));
        deleteButton.setOnAction(e -> deleteSelected());

        Button cancelButton = new Button(messages.text("history.cancel"));
        cancelButton.setOnAction(e -> service.cancel(service.currentJobProperty().get()));
        cancelButton.disableProperty().bind(service.runningProperty().not());

        // Everything that acts on a specific backup needs one selected.
        var noSelection = table.getSelectionModel().selectedItemProperty().isNull();
        restoreButton.disableProperty().bind(noSelection.or(service.runningProperty()));
        verifyButton.disableProperty().bind(noSelection.or(service.runningProperty()));
        deleteButton.disableProperty().bind(noSelection.or(service.runningProperty()));

        jobFilter.setPromptText(messages.text("history.allJobs"));
        jobFilter.valueProperty().addListener((obs, old, selected) -> applyFilter(selected));

        Button refreshButton = new Button(messages.text("history.refresh"));
        refreshButton.setOnAction(e -> {
            service.refreshHistory();
            refreshJobFilter();
        });

        return new ToolBar(runButton, restoreButton, verifyButton, deleteButton,
                cancelButton, new javafx.scene.control.Separator(),
                new Label(messages.text("history.jobFilter")), jobFilter, refreshButton);
    }

    private TableView<BackupRecord> buildTable() {
        TableColumn<BackupRecord, String> jobColumn = new TableColumn<>(messages.text("history.column.job"));
        jobColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().getJobName()));
        jobColumn.setPrefWidth(130);

        TableColumn<BackupRecord, Instant> whenColumn = new TableColumn<>(messages.text("history.column.taken"));
        whenColumn.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getStartedAt()));
        whenColumn.setCellFactory(column -> textCell(messages::dateTime));
        whenColumn.setPrefWidth(170);

        TableColumn<BackupRecord, BackupStatus> statusColumn =
                new TableColumn<>(messages.text("history.column.status"));
        statusColumn.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getStatus()));
        statusColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(BackupStatus status, boolean empty) {
                super.updateItem(status, empty);
                if (empty || status == null) {
                    setText(null);
                    setStyle("");
                    return;
                }
                setText(messages.status(status));
                // Colour rather than an icon so the pane needs no bundled resources.
                setStyle(switch (status) {
                    case SUCCESS -> "-fx-text-fill: #1a7f37; -fx-font-weight: bold;";
                    case PARTIAL -> "-fx-text-fill: #9a6700; -fx-font-weight: bold;";
                    case FAILED -> "-fx-text-fill: #cf222e; -fx-font-weight: bold;";
                    case CANCELLED -> "-fx-text-fill: #6e7781;";
                    default -> "";
                });
            }
        });
        statusColumn.setPrefWidth(90);

        TableColumn<BackupRecord, Long> sizeColumn = new TableColumn<>(messages.text("history.column.size"));
        sizeColumn.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getStoredSize()));
        sizeColumn.setCellFactory(column -> textCell(messages::size));
        sizeColumn.setPrefWidth(100);

        TableColumn<BackupRecord, Duration> durationColumn =
                new TableColumn<>(messages.text("history.column.duration"));
        durationColumn.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().duration()));
        durationColumn.setCellFactory(column -> textCell(messages::seconds));
        durationColumn.setPrefWidth(80);

        TableColumn<BackupRecord, String> whereColumn = new TableColumn<>(messages.text("history.column.storedOn"));
        whereColumn.setCellValueFactory(c -> new SimpleStringProperty(
                String.join(", ", c.getValue().availableLocations().stream()
                        .map(l -> l.getProviderName()).toList())));
        whereColumn.setPrefWidth(160);

        TableColumn<BackupRecord, RestoreTest> testColumn =
                new TableColumn<>(messages.text("history.column.restoreTest"));
        testColumn.setCellValueFactory(c -> new SimpleObjectProperty<>(c.getValue().getRestoreTest()));
        testColumn.setComparator(Comparator.nullsFirst(Comparator.comparing(RestoreTest::testedAt)));
        testColumn.setCellFactory(column -> new TableCell<>() {
            @Override
            protected void updateItem(RestoreTest test, boolean empty) {
                super.updateItem(test, empty);
                if (empty || test == null) {
                    setText(null);
                    setStyle("");
                    setTooltip(null);
                    return;
                }
                String when = messages.dateTime(test.testedAt());
                setText(messages.text(test.passed() ? "history.restoreTest.passed" : "history.restoreTest.failed", when));
                setStyle(test.passed() ? "-fx-text-fill: #1a7f37;" : "-fx-text-fill: #cf222e; -fx-font-weight: bold;");
                String how = messages.text("history.restoreTest.method." + test.method().name());
                String took = messages.seconds(test.duration());
                setTooltip(new Tooltip(test.passed()
                        ? messages.text("history.restoreTest.tooltip", how, took)
                        : messages.text("history.restoreTest.tooltipFailed", how, took, test.error())));
            }
        });
        testColumn.setPrefWidth(190);

        TableColumn<BackupRecord, String> detailColumn = new TableColumn<>(messages.text("history.column.details"));
        detailColumn.setCellValueFactory(c -> new SimpleStringProperty(details(c.getValue())));
        detailColumn.setPrefWidth(280);

        table.getColumns().setAll(List.of(jobColumn, whenColumn, statusColumn, sizeColumn,
                durationColumn, whereColumn, testColumn, detailColumn));
        table.setItems(filtered);
        table.getSelectionModel().setSelectionMode(SelectionMode.SINGLE);
        table.setPlaceholder(new Label(messages.text("history.placeholder")));
        VBox.setVgrow(table, Priority.ALWAYS);
        return table;
    }

    /** The type, whether it is encrypted, its compression, and why it failed if it did. */
    private String details(BackupRecord record) {
        StringBuilder sb = new StringBuilder(messages.type(record.getType()));
        if (record.isEncrypted()) {
            sb.append(" · ").append(messages.text("history.encrypted"));
        }
        if (!"none".equals(record.getCompressorId())) {
            sb.append(" · ").append(record.getCompressorId());
        }
        if (record.getErrorMessage() != null) {
            sb.append(" · ").append(record.getErrorMessage());
        }
        return sb.toString();
    }

    /** A cell showing its value as text, while the column still sorts by the value itself. */
    private static <T> TableCell<BackupRecord, T> textCell(Function<T, String> format) {
        return new TableCell<>() {
            @Override
            protected void updateItem(T value, boolean empty) {
                super.updateItem(value, empty);
                setText(empty || value == null ? null : format.apply(value));
            }
        };
    }

    private HBox buildStatusBar() {
        statusLabel.textProperty().bind(service.statusMessageProperty());
        progressBar.progressProperty().bind(service.progressProperty());
        progressBar.visibleProperty().bind(service.runningProperty());
        progressBar.setPrefWidth(220);

        Label countLabel = new Label();
        countLabel.textProperty().bind(Bindings.createStringBinding(
                () -> messages.text("history.count", filtered.size()), filtered));

        HBox spacer = new HBox();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox bar = new HBox(10, statusLabel, spacer, countLabel, progressBar);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 2, 2, 2));
        return bar;
    }

    private void applyFilter(String jobName) {
        filtered.setPredicate(record -> jobName == null || jobName.isBlank()
                || jobName.equals(record.getJobName()));
    }

    private void refreshJobFilter() {
        var names = FXCollections.observableArrayList(
                service.getManager().getJobs().stream().map(j -> j.getName()).sorted().toList());
        names.add(0, "");
        String current = jobFilter.getValue();
        jobFilter.setItems(names);
        if (current != null && names.contains(current)) {
            jobFilter.setValue(current);
        }
    }

    // ---------------------------------------------------------------- actions

    private void runSelectedJob() {
        String jobName = jobFilter.getValue();
        if (jobName == null || jobName.isBlank()) {
            var jobs = service.getManager().getJobs();
            if (jobs.size() == 1) {
                jobName = jobs.get(0).getName();
            } else {
                alert(Alert.AlertType.INFORMATION, messages.text("history.chooseJob.title"),
                        messages.text("history.chooseJob.text"));
                return;
            }
        }
        service.backup(jobName);
    }

    private void restoreSelected() {
        BackupRecord record = table.getSelectionModel().getSelectedItem();
        if (record == null) {
            return;
        }
        if (!record.getStatus().isRestorable()) {
            alert(Alert.AlertType.WARNING, messages.text("history.notRestorable.title"),
                    messages.text("history.notRestorable.text", messages.status(record.getStatus())));
            return;
        }

        Alert confirm = new Alert(Alert.AlertType.WARNING);
        messages.orient(confirm);
        confirm.setTitle(messages.text("history.confirmRestore.title"));
        confirm.setHeaderText(messages.text("history.confirmRestore.header", record.getFileName()));
        confirm.setContentText(messages.text("history.confirmRestore.text",
                messages.dateTime(record.getStartedAt())));
        confirm.getButtonTypes().setAll(cancelButton(),
                new ButtonType(messages.text("history.confirmRestore.button"), ButtonData.OK_DONE));

        Optional<ButtonType> choice = confirm.showAndWait();
        if (choice.isEmpty() || choice.get().getButtonData().isCancelButton()) {
            return;
        }

        service.restore(record.getId(), new RestoreEngine.RestoreOptions(),
                () -> alert(Alert.AlertType.INFORMATION, messages.text("history.restored.title"),
                        messages.text("history.restored.text")),
                error -> alert(Alert.AlertType.ERROR, messages.text("history.restoreFailed.title"),
                        message(error)));
    }

    private void verifySelected() {
        BackupRecord record = table.getSelectionModel().getSelectedItem();
        if (record == null) {
            return;
        }
        service.verify(record.getId(), ok -> alert(
                ok ? Alert.AlertType.INFORMATION : Alert.AlertType.ERROR,
                messages.text(ok ? "history.verified.title" : "history.verifyFailed.title"),
                messages.text(ok ? "history.verified.text" : "history.verifyFailed.text")));
    }

    private void deleteSelected() {
        BackupRecord record = table.getSelectionModel().getSelectedItem();
        if (record == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        messages.orient(confirm);
        confirm.setTitle(messages.text("history.confirmDelete.title"));
        confirm.setHeaderText(messages.text("history.confirmDelete.header", record.getFileName()));
        confirm.setContentText(messages.text("history.confirmDelete.text"));
        confirm.getButtonTypes().setAll(cancelButton(),
                new ButtonType(messages.text("history.delete"), ButtonData.OK_DONE));

        Optional<ButtonType> choice = confirm.showAndWait();
        if (choice.isPresent() && choice.get().getButtonData() == ButtonData.OK_DONE) {
            try {
                service.getManager().deleteBackup(record.getId());
                service.refreshHistory();
            } catch (RuntimeException e) {
                alert(Alert.AlertType.ERROR, messages.text("history.deleteFailed.title"), message(e));
            }
        }
    }

    /** JavaFX words its own Cancel button in the few languages it ships, which Arabic is not. */
    private ButtonType cancelButton() {
        return new ButtonType(messages.text("button.cancel"), ButtonData.CANCEL_CLOSE);
    }

    private static String message(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage() != null ? root.getMessage() : root.toString();
    }

    private void alert(Alert.AlertType type, String title, String message) {
        Alert alert = new Alert(type);
        messages.orient(alert);
        alert.setTitle(title);
        alert.setHeaderText(title);
        alert.setContentText(message);
        alert.getButtonTypes().setAll(new ButtonType(messages.text("button.ok"), ButtonData.OK_DONE));
        alert.initOwner(getScene() != null ? getScene().getWindow() : null);
        alert.showAndWait();
    }

    public TableView<BackupRecord> getTable() {
        return table;
    }

    /** Restricts the pane to one job and hides the filter. */
    public void pinToJob(String jobName) {
        jobFilter.setValue(jobName);
        jobFilter.setVisible(false);
        jobFilter.setManaged(false);
        applyFilter(jobName);
    }
}
