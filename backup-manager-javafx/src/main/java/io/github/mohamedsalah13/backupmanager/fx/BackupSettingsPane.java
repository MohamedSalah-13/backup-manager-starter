package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.RetentionRule;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings.Destination;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationTypes;
import io.github.mohamedsalah13.backupmanager.core.settings.SecretStore;
import io.github.mohamedsalah13.backupmanager.core.storage.StorageCheck;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.NodeOrientation;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The settings of one backup job, for the person who uses the application rather than the one who
 * wrote it (#19): where the backups go, whether they are encrypted, how long they are kept and
 * when the job runs. It edits a {@link BackupSettings}; the job's source stays in the code.
 *
 * <pre>{@code
 * SecretStore secrets = new FileSecretStore(appFolder.resolve("secrets.json"));
 * BackupSettingsPane pane = new BackupSettingsPane(settings, secrets, messages);
 * pane.setOnSave(saved -> {
 *     saved.write(settingsFile);
 *     manager.registerJob(saved.applyTo(BackupJob.builder("customers").source(source), secrets).build());
 * });
 * }</pre>
 *
 * <p>Destinations are offered by {@link DestinationType}: a folder or network share always, and S3,
 * Google Drive and Dropbox when their modules are on the classpath. <em>Test connection</em> writes
 * a small file to the selected destination, reads it back and deletes it ({@link StorageCheck}),
 * off the FX thread, and shows the free space when the destination reports it.
 *
 * <p>Nothing is written anywhere until <em>Save</em>: then the secrets typed in, the encryption
 * password and a destination's keys and tokens, go to the {@link SecretStore}, never into the
 * settings, and the settings go to the handler. A password that is replaced stays in the store,
 * and so does one whose encryption is turned off: the backups made with it still restore. The
 * pane says so, and warns that a lost password means the encrypted backups are lost. Save is
 * refused while any problem is listed.
 *
 * <p>The pane is in the language of its {@link BackupMessages}, laid out right to left for a
 * language written that way. Paths, keys, addresses and passwords stay left to right, as they
 * are written.
 */
public class BackupSettingsPane extends VBox {

    /** Receives the settings Save produced: typically writes them, and registers the job anew. */
    @FunctionalInterface
    public interface SaveHandler {
        void saved(BackupSettings settings) throws Exception;
    }

    private static final String ERROR_STYLE = "-fx-text-fill: #cf222e;";
    private static final String OK_STYLE = "-fx-text-fill: #1a7f37;";
    private static final String WARNING_STYLE = "-fx-text-fill: #9a6700; -fx-font-weight: bold;";
    private static final String HINT_STYLE = "-fx-text-fill: #57606a; -fx-font-size: 0.9em;";

    private final SecretStore secrets;
    private final BackupMessages messages;
    private final List<DestinationType> types;
    private BackupSettings saved;
    private boolean passwordSaved;
    /** Set while the pane changes its own controls, so that is not taken for an edit. */
    private boolean quiet;
    private String result = "";
    private String resultStyle = OK_STYLE;
    private SaveHandler onSave;

    private final ObservableList<DestinationEditor> editors = FXCollections.observableArrayList();
    private final ListView<DestinationEditor> destinationList = new ListView<>(editors);
    private final MenuButton addButton = new MenuButton();
    private final Button removeButton = new Button();
    private final StackPane editorHolder = new StackPane();
    private final Button testButton = new Button();
    private final Label testResult = new Label();
    private final Label destinationsNote = new Label();
    private final ReadOnlyBooleanWrapper testing = new ReadOnlyBooleanWrapper(false);

    private final CheckBox encrypt = new CheckBox();
    private final PasswordField password = new PasswordField();
    private final PasswordField repeat = new PasswordField();
    private final Label passwordState = new Label();
    private final Label encryptionWarning = new Label();
    private final Label encryptionNote = new Label();

    private final Spinner<Integer> keepLast = count(0, 10_000);
    private final Spinner<Integer> keepDaily = count(0, 10_000);
    private final Spinner<Integer> keepWeekly = count(0, 10_000);
    private final Spinner<Integer> keepMonthly = count(0, 10_000);
    private final Spinner<Integer> keepYearly = count(0, 1_000);
    private final Spinner<Integer> maxAgeDays = count(0, 100_000);
    private final Spinner<Integer> minimumKept = count(0, 10_000);

    private final ScheduleEditorPane scheduleEditor;

    private final ObservableList<String> problems = FXCollections.observableArrayList();
    private final Label status = new Label();
    private final Button saveButton = new Button();

    /** In the machine's language; see {@link BackupMessages#forDefaultLocale()}. */
    public BackupSettingsPane(BackupSettings settings, SecretStore secrets) {
        this(settings, secrets, BackupMessages.forDefaultLocale());
    }

    public BackupSettingsPane(BackupSettings settings, SecretStore secrets, BackupMessages messages) {
        this.saved = Objects.requireNonNull(settings, "settings");
        this.secrets = Objects.requireNonNull(secrets, "secrets");
        this.messages = Objects.requireNonNull(messages, "messages");
        this.types = DestinationTypes.available();
        this.scheduleEditor = new ScheduleEditorPane(settings.getSchedule().orElse(Schedule.manual()), messages);
        messages.orient(this);
        setSpacing(10);
        setPadding(new Insets(12));

        TabPane tabs = new TabPane(
                tab("settings.tab.destinations", buildDestinations()),
                tab("settings.tab.encryption", buildEncryption()),
                tab("settings.tab.retention", buildRetention()),
                tab("settings.tab.schedule", scheduleEditor));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(tabs, Priority.ALWAYS);

        saveButton.setText(messages.text("settings.save"));
        saveButton.setId("settings-save");
        saveButton.setDefaultButton(true);
        saveButton.setOnAction(event -> saveClicked());
        status.setId("settings-status");
        status.setWrapText(true);
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);
        HBox bar = new HBox(10, status, saveButton);

        getChildren().addAll(tabs, bar);

        load(settings);
        wire();
        validate();
    }

    // ------------------------------------------------------------------ layout

    private Tab tab(String key, Node content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        Tab tab = new Tab(messages.text(key), scroll);
        tab.setId(key);
        return tab;
    }

    private Node buildDestinations() {
        Label intro = wrapping(messages.text("settings.destinations.intro"));

        addButton.setText(messages.text("settings.add"));
        addButton.setId("settings-add");
        for (DestinationType type : types) {
            MenuItem item = new MenuItem(typeLabel(type));
            item.setId("settings-add-" + type.id());
            item.setOnAction(event -> addDestination(type));
            addButton.getItems().add(item);
        }
        removeButton.setText(messages.text("settings.remove"));
        removeButton.setId("settings-remove");
        removeButton.setOnAction(event -> removeSelected());

        destinationList.setId("settings-destinations");
        destinationList.setPrefHeight(130);
        destinationList.setPlaceholder(wrapping(messages.text("settings.destinations.empty")));
        destinationList.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(DestinationEditor editor, boolean empty) {
                super.updateItem(editor, empty);
                setText(empty || editor == null ? null : editor.row());
            }
        });

        testButton.setText(messages.text("settings.test"));
        testButton.setId("settings-test");
        testButton.setOnAction(event -> testSelected());
        testResult.setId("settings-test-result");
        testResult.setWrapText(true);
        destinationsNote.setId("settings-destinations-note");
        destinationsNote.setStyle(WARNING_STYLE);
        destinationsNote.setWrapText(true);

        VBox box = new VBox(10, intro, new HBox(8, addButton, removeButton), destinationList,
                destinationsNote, editorHolder, testButton, testResult);
        box.setPadding(new Insets(10));
        return box;
    }

    private Node buildEncryption() {
        encrypt.setText(messages.text("settings.encrypt"));
        encrypt.setId("settings-encrypt");
        password.setId("settings-password");
        repeat.setId("settings-repeat");
        // A password is typed as it is, whatever the language around it.
        password.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);
        repeat.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);

        passwordState.setText(messages.text("settings.passwordSaved"));
        passwordState.setWrapText(true);
        encryptionWarning.setText(messages.text("settings.encryption.warning"));
        encryptionWarning.setId("settings-encryption-warning");
        encryptionWarning.setStyle(WARNING_STYLE);
        encryptionWarning.setWrapText(true);
        encryptionNote.setId("settings-encryption-note");
        encryptionNote.setWrapText(true);

        GridPane grid = grid();
        grid.addRow(0, new Label(messages.text("settings.password")), password);
        grid.addRow(1, new Label(messages.text("settings.repeat")), repeat);

        VBox box = new VBox(10, encrypt, grid, passwordState, encryptionWarning, encryptionNote);
        box.setPadding(new Insets(10));
        return box;
    }

    private Node buildRetention() {
        GridPane grid = grid();
        int row = 0;
        for (Object[] rule : new Object[][]{
                {"keepLast", keepLast}, {"daily", keepDaily}, {"weekly", keepWeekly}, {"monthly", keepMonthly},
                {"yearly", keepYearly}, {"maxAge", maxAgeDays}, {"minimum", minimumKept}}) {
            String key = "settings.retention." + rule[0];
            @SuppressWarnings("unchecked")
            Spinner<Integer> spinner = (Spinner<Integer>) rule[1];
            spinner.setId("settings-retention-" + rule[0]);
            grid.addRow(row++, new Label(messages.text(key)), spinner, new Label(messages.text(key + ".unit")));
        }
        VBox box = new VBox(10, wrapping(messages.text("settings.retention.intro")), grid);
        box.setPadding(new Insets(10));
        return box;
    }

    private static GridPane grid() {
        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);
        return grid;
    }

    private static Label wrapping(String text) {
        Label label = new Label(text);
        label.setWrapText(true);
        return label;
    }

    private static Spinner<Integer> count(int min, int max) {
        Spinner<Integer> spinner = new Spinner<>(min, max, min);
        spinner.setEditable(true);
        spinner.setPrefWidth(100);
        // A number typed and not yet confirmed with Enter still counts when Save is pressed.
        spinner.getEditor().textProperty().addListener((obs, old, text) -> {
            try {
                int value = Integer.parseInt(text.trim());
                if (value >= min && value <= max && value != spinner.getValue()) {
                    spinner.getValueFactory().setValue(value);
                }
            } catch (NumberFormatException notYetANumber) {
                // Keep the last value until the text is one.
            }
        });
        return spinner;
    }

    // ------------------------------------------------------------------ state

    private void load(BackupSettings settings) {
        quiet = true;
        try {
            for (Destination destination : settings.getDestinations()) {
                editors.add(new DestinationEditor(destination, findType(destination.type()).orElse(null)));
            }
            if (!editors.isEmpty()) {
                destinationList.getSelectionModel().selectFirst();
            }
            encrypt.setSelected(settings.isEncrypted());
            passwordSaved = readQuietly(() -> settings.hasPassword(secrets));

            RetentionRule retention = settings.getRetention();
            keepLast.getValueFactory().setValue(retention.getKeepLast());
            keepDaily.getValueFactory().setValue(retention.getKeepDaily());
            keepWeekly.getValueFactory().setValue(retention.getKeepWeekly());
            keepMonthly.getValueFactory().setValue(retention.getKeepMonthly());
            keepYearly.getValueFactory().setValue(retention.getKeepYearly());
            maxAgeDays.getValueFactory().setValue(
                    retention.getMaxAge() != null ? (int) Math.min(100_000, retention.getMaxAge().toDays()) : 0);
            minimumKept.getValueFactory().setValue(retention.getMinimumKept());
        } finally {
            quiet = false;
        }
    }

    private Optional<DestinationType> findType(String id) {
        return types.stream().filter(type -> type.id().equals(id)).findFirst();
    }

    private void wire() {
        destinationList.getSelectionModel().selectedItemProperty().addListener((obs, old, editor) -> {
            editorHolder.getChildren().setAll(editor != null ? List.of(editor.form) : List.of());
            testResult.setText("");
            updateButtons();
        });
        Optional.ofNullable(destinationList.getSelectionModel().getSelectedItem())
                .ifPresent(editor -> editorHolder.getChildren().setAll(editor.form));

        encrypt.selectedProperty().addListener((obs, old, on) -> edited());
        password.textProperty().addListener((obs, old, text) -> edited());
        repeat.textProperty().addListener((obs, old, text) -> edited());
        for (Spinner<Integer> spinner : List.of(keepLast, keepDaily, keepWeekly, keepMonthly, keepYearly,
                maxAgeDays, minimumKept)) {
            spinner.valueProperty().addListener((obs, old, value) -> edited());
        }
        scheduleEditor.scheduleProperty().addListener((obs, old, schedule) -> edited());
        // An invalid cron expression leaves the schedule as it was, so only this changes.
        scheduleEditor.problemProperty().addListener((obs, old, problem) -> edited());
        testing.addListener((obs, old, running) -> updateButtons());
        updateButtons();
    }

    private void edited() {
        if (quiet) {
            return;
        }
        result = "";
        validate();
    }

    private void updateButtons() {
        DestinationEditor selected = destinationList.getSelectionModel().getSelectedItem();
        removeButton.setDisable(selected == null);
        testButton.setDisable(selected == null || selected.type == null || testing.get());
        testButton.setText(messages.text(testing.get() ? "settings.testing" : "settings.test"));
    }

    private void validate() {
        List<String> found = new ArrayList<>();
        if (editors.isEmpty()) {
            found.add(messages.text("settings.problem.noDestination"));
        }
        Set<String> names = new HashSet<>();
        for (DestinationEditor editor : editors) {
            found.addAll(editor.problems());
            String name = editor.name.getText().trim();
            if (!name.isEmpty() && !names.add(name)) {
                found.add(messages.text("settings.problem.sameName", name));
            }
        }
        boolean on = encrypt.isSelected();
        if (on && !passwordSaved && password.getText().isEmpty()) {
            found.add(messages.text("settings.problem.noPassword"));
        }
        if (on && !password.getText().equals(repeat.getText())) {
            found.add(messages.text("settings.problem.passwordsDiffer"));
        }
        if (!scheduleEditor.getProblem().isEmpty()) {
            found.add(messages.text("settings.problem.schedule", scheduleEditor.getProblem()));
        }
        problems.setAll(found);

        // A backup names the destination it went to, and is fetched from the one of that name.
        List<String> left = saved.getDestinations().stream().map(Destination::name)
                .filter(name -> !names.contains(name)).toList();
        destinationsNote.setText(left.isEmpty() ? ""
                : messages.text("settings.destinations.left", String.join(", ", left)));
        show(destinationsNote, !left.isEmpty());

        password.setDisable(!on);
        repeat.setDisable(!on);
        show(passwordState, on && passwordSaved);
        show(encryptionWarning, on);
        String note = on && passwordSaved && !password.getText().isEmpty() ? "settings.encryption.changing"
                : !on && passwordSaved ? "settings.encryption.off" : null;
        encryptionNote.setText(note != null ? messages.text(note) : "");
        show(encryptionNote, note != null);

        saveButton.setDisable(!problems.isEmpty());
        if (!problems.isEmpty()) {
            status.setText(problems.get(0));
            status.setStyle(ERROR_STYLE);
        } else {
            status.setText(result);
            status.setStyle(resultStyle);
        }
        destinationList.refresh();
    }

    private static void show(Node node, boolean visible) {
        node.setVisible(visible);
        node.setManaged(visible);
    }

    // ----------------------------------------------------------- destinations

    private void addDestination(DestinationType type) {
        String name = type.id();
        for (int n = 2; nameTaken(name); n++) {
            name = type.id() + "-" + n;
        }
        DestinationEditor editor = new DestinationEditor(Destination.create(type.id(), name, Map.of()), type);
        editors.add(editor);
        destinationList.getSelectionModel().select(editor);
        edited();
    }

    private boolean nameTaken(String name) {
        return editors.stream().anyMatch(editor -> editor.name.getText().trim().equals(name));
    }

    private void removeSelected() {
        DestinationEditor selected = destinationList.getSelectionModel().getSelectedItem();
        if (selected != null) {
            editors.remove(selected);
            edited();
        }
    }

    private void testSelected() {
        DestinationEditor editor = destinationList.getSelectionModel().getSelectedItem();
        if (editor == null || editor.type == null || testing.get()) {
            return;
        }
        List<String> missing = editor.problems();
        if (!missing.isEmpty()) {
            showTest(messages.text("settings.test.cannotStart", missing.get(0)), ERROR_STYLE);
            return;
        }
        Map<String, String> values;
        try {
            values = editor.values();
        } catch (IOException e) {
            showTest(messages.text("settings.test.cannotStart", describe(e)), ERROR_STYLE);
            return;
        }
        DestinationType type = editor.type;
        String name = editor.name.getText().trim();
        Task<StorageCheck.Result> check = new Task<>() {
            @Override
            protected StorageCheck.Result call() {
                StorageProvider provider = type.create(name, values);
                try {
                    return StorageCheck.run(provider);
                } finally {
                    try {
                        provider.close();
                    } catch (Exception ignored) {
                        // The check's own result is what matters.
                    }
                }
            }
        };
        check.setOnSucceeded(event -> {
            testing.set(false);
            if (destinationList.getSelectionModel().getSelectedItem() == editor) {
                showCheck(check.getValue());
            }
        });
        check.setOnFailed(event -> {
            testing.set(false);
            if (destinationList.getSelectionModel().getSelectedItem() == editor) {
                showTest(messages.text("settings.test.cannotStart", describe(check.getException())), ERROR_STYLE);
            }
        });
        testing.set(true);
        showTest(messages.text("settings.testing"), "");
        Thread worker = new Thread(check, "backup-settings-test");
        worker.setDaemon(true);
        worker.start();
    }

    private void showCheck(StorageCheck.Result check) {
        if (!check.ok()) {
            showTest(messages.text("settings.test.failed." + check.failedStep().name(), check.error()), ERROR_STYLE);
            return;
        }
        String space = check.availableSpace() >= 0
                ? messages.text("settings.test.space", messages.size(check.availableSpace()))
                : messages.text("settings.test.noSpace");
        showTest(messages.text("settings.test.ok") + " " + space, OK_STYLE);
    }

    private void showTest(String text, String style) {
        testResult.setText(text);
        testResult.setStyle(style);
    }

    // ------------------------------------------------------------------ saving

    /**
     * Called by Save with the settings, once their secrets are in the store and before the
     * secrets of the destinations removed are forgotten. When it throws, nothing is taken as
     * saved; see {@link #save()}.
     */
    public void setOnSave(SaveHandler handler) {
        this.onSave = handler;
    }

    /** What is wrong with the settings as they stand, in this pane's language. Empty when Save is allowed. */
    public ObservableList<String> getProblems() {
        return FXCollections.unmodifiableObservableList(problems);
    }

    /** True while a connection test runs. */
    public ReadOnlyBooleanProperty testingProperty() {
        return testing.getReadOnlyProperty();
    }

    /**
     * The settings as the pane shows them, without writing anything: the secrets typed in and
     * not yet saved are in none of them.
     */
    public BackupSettings currentSettings() {
        return saved
                .withDestinations(editors.stream().map(DestinationEditor::toDestination).toList())
                .withEncrypted(encrypt.isSelected())
                .withRetention(retention())
                .withSchedule(scheduleEditor.getSchedule());
    }

    private RetentionRule retention() {
        int days = maxAgeDays.getValue();
        return new RetentionRule()
                .setKeepLast(keepLast.getValue())
                .setKeepDaily(keepDaily.getValue())
                .setKeepWeekly(keepWeekly.getValue())
                .setKeepMonthly(keepMonthly.getValue())
                .setKeepYearly(keepYearly.getValue())
                .setMaxAge(days > 0 ? Duration.ofDays(days) : null)
                .setMinimumKept(minimumKept.getValue());
    }

    /**
     * Saves what the pane shows, as the Save button does: writes the secrets typed in to the
     * {@link SecretStore}, makes a new password the current one while keeping the one it
     * replaces, and hands the settings to the {@linkplain #setOnSave save handler}, which writes
     * them. Only once the handler has returned are the secrets of the destinations removed
     * forgotten and the settings taken as saved. When it throws, the settings saved before stay
     * the pane's, with every secret they need, and the fields keep what was typed for another try.
     *
     * @throws IllegalStateException when {@link #getProblems()} is not empty
     * @throws Exception             what the secret store or the save handler threw
     */
    public BackupSettings save() throws Exception {
        if (!problems.isEmpty()) {
            throw new IllegalStateException(problems.get(0));
        }
        BackupSettings next = currentSettings();
        // Written before the handler, which builds the job from them, and removing nothing the
        // settings saved before need: a new password keeps the one it replaces.
        for (DestinationEditor editor : editors) {
            Destination destination = editor.toDestination();
            for (Map.Entry<String, TextInputControl> field : editor.secretFields().entrySet()) {
                String typed = field.getValue().getText();
                if (!typed.isEmpty()) {
                    char[] value = typed.toCharArray();
                    try {
                        secrets.put(next.secretKey(destination, field.getKey()), value);
                    } finally {
                        Arrays.fill(value, '\0');
                    }
                }
            }
        }
        if (encrypt.isSelected() && !password.getText().isEmpty()) {
            char[] typed = password.getText().toCharArray();
            try {
                next.changePassword(secrets, typed);
            } finally {
                Arrays.fill(typed, '\0');
            }
        }
        if (onSave != null) {
            onSave.saved(next);
        }
        // Only now: had the handler failed, the settings it did not replace would still name
        // these destinations, and could not make them again without their secrets.
        for (Destination before : saved.getDestinations()) {
            if (next.findDestination(before.id()).isEmpty()) {
                saved.forgetSecrets(before, secrets);
            }
        }
        saved = next;
        quiet = true;
        try {
            password.clear();
            repeat.clear();
            passwordSaved = readQuietly(() -> next.hasPassword(secrets));
            for (DestinationEditor editor : editors) {
                editor.secretsSaved();
            }
        } finally {
            quiet = false;
        }
        validate();
        return next;
    }

    private void saveClicked() {
        try {
            save();
            result = messages.text("settings.saved");
            resultStyle = OK_STYLE;
        } catch (Exception e) {
            result = messages.text("settings.saveFailed", describe(e));
            resultStyle = ERROR_STYLE;
        }
        validate();
    }

    private interface IoCheck {
        boolean get() throws IOException;
    }

    /** Reading the store must not stop the pane from opening; a failure reads as "not saved". */
    private boolean readQuietly(IoCheck check) {
        try {
            return check.get();
        } catch (IOException e) {
            result = messages.text("settings.saveFailed", describe(e));
            resultStyle = ERROR_STYLE;
            return false;
        }
    }

    private static String describe(Throwable error) {
        Throwable shown = error;
        while ((shown.getMessage() == null || shown.getMessage().isBlank()) && shown.getCause() != null) {
            shown = shown.getCause();
        }
        String message = shown.getMessage();
        return message == null || message.isBlank() ? shown.getClass().getSimpleName() : message;
    }

    private String typeLabel(DestinationType type) {
        return messages.textOr("settings.type." + type.id(), type.displayName());
    }

    private Window window() {
        return getScene() != null ? getScene().getWindow() : null;
    }

    // ------------------------------------------------------------- one editor

    /** One destination: its form, and what it holds. */
    private final class DestinationEditor {

        final String id;
        final String typeId;
        /** Null when its module is not on the classpath: then its options are kept as they are. */
        final DestinationType type;
        final Map<String, String> keptOptions;
        final TextField name = new TextField();
        final Map<String, TextInputControl> texts = new LinkedHashMap<>();
        final Map<String, CheckBox> flags = new LinkedHashMap<>();
        final Set<String> savedSecrets = new HashSet<>();
        final GridPane form = grid();

        DestinationEditor(Destination destination, DestinationType type) {
            this.id = destination.id();
            this.typeId = destination.type();
            this.type = type;
            this.keptOptions = destination.options();
            name.setText(destination.name());
            name.setId("settings-name");
            name.textProperty().addListener((obs, old, text) -> edited());
            buildForm(destination);
        }

        private void buildForm(Destination destination) {
            ColumnConstraints labels = new ColumnConstraints();
            ColumnConstraints values = new ColumnConstraints();
            values.setHgrow(Priority.ALWAYS);
            form.getColumnConstraints().setAll(labels, values);

            int row = 0;
            form.addRow(row++, new Label(messages.text("settings.name")), name);
            if (type == null) {
                String module = DestinationTypes.moduleOf(typeId).orElse(typeId);
                Label missing = wrapping(messages.text("settings.missingModule", module));
                missing.setStyle(ERROR_STYLE);
                form.add(missing, 0, row, 2, 1);
                return;
            }
            for (DestinationType.Field field : type.fields()) {
                String label = messages.textOr("settings.field." + type.id() + "." + field.key(), field.label());
                String value = destination.options().getOrDefault(field.key(), "");
                if (field.kind() == DestinationType.Kind.FLAG) {
                    CheckBox flag = new CheckBox(label);
                    flag.setId("settings-field-" + field.key());
                    flag.setSelected(Boolean.parseBoolean(value));
                    flag.selectedProperty().addListener((obs, old, on) -> edited());
                    flags.put(field.key(), flag);
                    form.add(flag, 0, row++, 2, 1);
                } else {
                    TextInputControl input = field.isSecret() ? new PasswordField() : new TextField(value);
                    input.setId("settings-field-" + field.key());
                    // Paths, keys and addresses are written left to right in every language.
                    input.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);
                    input.textProperty().addListener((obs, old, text) -> edited());
                    texts.put(field.key(), input);
                    Node control = input;
                    if (field.kind() == DestinationType.Kind.FOLDER || field.kind() == DestinationType.Kind.FILE) {
                        control = withBrowse(input, field.kind());
                    }
                    form.addRow(row++, new Label(field.required() ? label + " *" : label), control);
                }
                String hint = messages.textOr("settings.hint." + type.id() + "." + field.key(), field.hint());
                if (hint != null && !hint.isBlank()) {
                    Label hintLabel = wrapping(hint);
                    hintLabel.setId("settings-hint-" + field.key());
                    hintLabel.setStyle(HINT_STYLE);
                    form.add(hintLabel, 1, row++);
                }
            }
            secretsSaved();
        }

        private Node withBrowse(TextInputControl input, DestinationType.Kind kind) {
            Button browse = new Button(messages.text("settings.browse"));
            browse.setOnAction(event -> {
                File current = input.getText().isBlank() ? null : new File(input.getText().trim());
                File chosen;
                if (kind == DestinationType.Kind.FOLDER) {
                    DirectoryChooser chooser = new DirectoryChooser();
                    if (current != null && current.isDirectory()) {
                        chooser.setInitialDirectory(current);
                    }
                    chosen = chooser.showDialog(window());
                } else {
                    FileChooser chooser = new FileChooser();
                    if (current != null && current.getParentFile() != null && current.getParentFile().isDirectory()) {
                        chooser.setInitialDirectory(current.getParentFile());
                    }
                    chosen = chooser.showOpenDialog(window());
                }
                if (chosen != null) {
                    input.setText(chosen.getAbsolutePath());
                }
            });
            HBox.setHgrow(input, Priority.ALWAYS);
            HBox box = new HBox(6, input, browse);
            box.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);
            return box;
        }

        /** Re-reads which secrets the store holds, after a save or on opening. */
        void secretsSaved() {
            savedSecrets.clear();
            if (type == null) {
                return;
            }
            Destination destination = toDestination();
            for (DestinationType.Field field : type.fields()) {
                if (!field.isSecret()) {
                    continue;
                }
                TextInputControl input = texts.get(field.key());
                input.clear();
                boolean present = readQuietly(() -> {
                    Optional<char[]> secret = secrets.get(saved.secretKey(destination, field.key()));
                    secret.ifPresent(value -> Arrays.fill(value, '\0'));
                    return secret.isPresent();
                });
                if (present) {
                    savedSecrets.add(field.key());
                }
                input.setPromptText(present ? messages.text("settings.secretSaved") : null);
            }
        }

        Map<String, TextInputControl> secretFields() {
            Map<String, TextInputControl> secret = new LinkedHashMap<>();
            if (type != null) {
                for (DestinationType.Field field : type.fields()) {
                    if (field.isSecret()) {
                        secret.put(field.key(), texts.get(field.key()));
                    }
                }
            }
            return secret;
        }

        /** The destination as the settings keep it: no secret in it. */
        Destination toDestination() {
            if (type == null) {
                return new Destination(id, typeId, name.getText().trim(), keptOptions);
            }
            Map<String, String> options = new LinkedHashMap<>();
            for (DestinationType.Field field : type.fields()) {
                if (field.isSecret()) {
                    continue;
                }
                if (field.kind() == DestinationType.Kind.FLAG) {
                    if (flags.get(field.key()).isSelected()) {
                        options.put(field.key(), "true");
                    }
                } else {
                    String text = texts.get(field.key()).getText().trim();
                    if (!text.isEmpty()) {
                        options.put(field.key(), text);
                    }
                }
            }
            return new Destination(id, typeId, name.getText().trim(), options);
        }

        /** Every value, the secrets included: those typed in, else those saved. */
        Map<String, String> values() throws IOException {
            Destination destination = toDestination();
            Map<String, String> values = new LinkedHashMap<>(destination.options());
            for (Map.Entry<String, TextInputControl> field : secretFields().entrySet()) {
                String typed = field.getValue().getText();
                if (!typed.isEmpty()) {
                    values.put(field.getKey(), typed);
                } else if (savedSecrets.contains(field.getKey())) {
                    Optional<char[]> secret = secrets.get(saved.secretKey(destination, field.getKey()));
                    if (secret.isPresent()) {
                        values.put(field.getKey(), new String(secret.get()));
                        Arrays.fill(secret.get(), '\0');
                    }
                }
            }
            return values;
        }

        List<String> problems() {
            String shownName = name.getText().trim();
            if (shownName.isEmpty()) {
                return List.of(messages.text("settings.problem.noName"));
            }
            if (type == null) {
                return List.of(messages.text("settings.problem.missingModule", shownName,
                        DestinationTypes.moduleOf(typeId).orElse(typeId)));
            }
            List<String> found = new ArrayList<>();
            for (DestinationType.Field field : type.fields()) {
                if (!field.required() || field.kind() == DestinationType.Kind.FLAG) {
                    continue;
                }
                boolean empty = texts.get(field.key()).getText().isBlank()
                        && !(field.isSecret() && savedSecrets.contains(field.key()));
                if (empty) {
                    found.add(messages.text("settings.problem.required", shownName,
                            messages.textOr("settings.field." + type.id() + "." + field.key(), field.label())));
                }
            }
            return found;
        }

        String row() {
            String what = type != null ? typeLabel(type) : typeId;
            String where;
            try {
                where = type != null ? type.summary(toDestination().options()) : "";
            } catch (RuntimeException e) {
                where = "";
            }
            // A path or a bucket keeps its order inside a right-to-left row.
            return where.isBlank()
                    ? messages.text("settings.row.short", name.getText().trim(), what)
                    : messages.text("settings.row", name.getText().trim(), what, messages.leftToRight(where));
        }
    }
}
