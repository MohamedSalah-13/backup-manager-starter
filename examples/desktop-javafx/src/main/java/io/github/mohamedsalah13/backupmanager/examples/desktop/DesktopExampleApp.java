package io.github.mohamedsalah13.backupmanager.examples.desktop;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.FileSecretStore;
import io.github.mohamedsalah13.backupmanager.core.settings.SecretStore;
import io.github.mohamedsalah13.backupmanager.fx.BackupDashboardPane;
import io.github.mohamedsalah13.backupmanager.fx.BackupHistoryPane;
import io.github.mohamedsalah13.backupmanager.fx.BackupMessages;
import io.github.mohamedsalah13.backupmanager.fx.BackupSettingsPane;
import io.github.mohamedsalah13.backupmanager.fx.FxBackupService;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Desktop application showing the library end to end: a SQLite database and a documents
 * folder, backed up to two locations, encrypted, on a schedule, with the ready-made panes
 * for history and settings.
 *
 * <p>Run it from this module's own directory, after {@code mvn install} at the repository
 * root. Running it from there with {@code -pl} fails: the {@code javafx} plugin prefix is
 * resolved against the root POM, which does not declare the plugin.
 * <pre>
 *   cd examples/desktop-javafx &amp;&amp; mvn javafx:run
 * </pre>
 *
 * <p>Everything it writes lives under {@code ./demo-data}, so deleting that folder resets
 * the example completely. The Settings tab saves the database job's settings in
 * {@code settings.json} there, and its passwords in {@code secrets.json}, a file only the
 * user who runs it can read.
 *
 * <p>The panes are in the machine's language. To see them in Arabic, laid out right to left,
 * on any machine: {@code mvn javafx:run -Djavafx.args="--lang=ar"}. The example's own
 * controls above the tabs stay in English.
 */
public class DesktopExampleApp extends Application {

    private static final Logger log = LoggerFactory.getLogger(DesktopExampleApp.class);

    private static final Path ROOT = Path.of("./demo-data");
    private static final Path SETTINGS = ROOT.resolve("settings.json");

    private BackupManager manager;
    private BackupMessages messages;
    private FxBackupService service;
    private DemoDatabase database;
    private SecretStore secrets;
    private BackupSettings settings;
    private Label rowCountLabel;
    private boolean closing;

    @Override
    public void init() throws Exception {
        database = new DemoDatabase(ROOT.resolve("app/customers.db"));
        database.createIfMissing();

        Path documents = ROOT.resolve("app/documents");
        if (!Files.exists(documents)) {
            Files.createDirectories(documents);
            Files.writeString(documents.resolve("notes.txt"), "Covered by the documents job.\n");
            Files.writeString(documents.resolve("scratch.tmp"), "Excluded by **/*.tmp.\n");
        }

        // The settings file names the destinations and says whether to encrypt; the
        // passwords and keys are in the secret store, never in the settings.
        secrets = new FileSecretStore(ROOT.resolve("secrets.json"));
        settings = DemoBackupSetup.loadSettings(ROOT, SETTINGS, secrets);
        manager = DemoBackupSetup.createManager(ROOT, database.getFile(), documents, settings, secrets);

        manager.start();
        String language = getParameters().getNamed().get("lang");
        messages = language != null
                ? BackupMessages.forLocale(Locale.forLanguageTag(language))
                : BackupMessages.forDefaultLocale();
        service = new FxBackupService(manager, messages);
    }

    @Override
    public void start(Stage stage) {
        TabPane tabs = new TabPane(
                new Tab("Overview", new BackupDashboardPane(manager, messages)),
                new Tab("History", new BackupHistoryPane(service)),
                new Tab("Settings", buildSettingsPane()));
        tabs.getTabs().forEach(tab -> tab.setClosable(false));

        BorderPane layout = new BorderPane();
        // The tabs follow the panes' direction, so Arabic tabs start on the right.
        layout.setNodeOrientation(messages.getOrientation());
        layout.setTop(buildDemoBar());
        layout.setCenter(tabs);

        stage.setTitle("Backup Manager — desktop example");
        stage.setScene(new Scene(layout, 1080, 680));
        stage.setOnCloseRequest(event -> {
            // Closing takes one last backup of the jobs that ask for it (see DemoBackupSetup).
            // It runs off the JavaFX thread, so the window keeps painting while it waits.
            event.consume();
            if (closing) {
                return;
            }
            closing = true;
            layout.setDisable(true);
            stage.setTitle("Backing up before closing…");
            Thread.ofPlatform().name("backup-on-close").start(() -> {
                manager.backupOnShutdown();
                Platform.exit();
            });
        });
        stage.show();

        log.info("Backups are written under {}", ROOT.toAbsolutePath());
    }

    /**
     * The database job's destinations, password, retention and schedule. Save builds the job
     * from what was saved before writing anything, so settings that cannot make a job are
     * refused, then writes them and puts the new job in place of the old one.
     */
    private BackupSettingsPane buildSettingsPane() {
        BackupSettingsPane pane = new BackupSettingsPane(settings, secrets, messages);
        pane.setOnSave(saved -> {
            BackupJob job = DemoBackupSetup.databaseJob(database.getFile(), saved, secrets);
            saved.write(SETTINGS);
            manager.registerJob(job);
            settings = saved;
        });
        return pane;
    }

    /**
     * Controls that exist only to make the library's behaviour visible: change the data,
     * back up, change it again, then restore and watch the row count go back.
     */
    private VBox buildDemoBar() {
        rowCountLabel = new Label();
        refreshRowCount();

        Button addRow = new Button("Add a customer");
        addRow.setOnAction(e -> {
            try {
                database.addCustomer("Added at " + java.time.LocalTime.now().withNano(0));
                refreshRowCount();
            } catch (Exception ex) {
                new Alert(Alert.AlertType.ERROR, ex.getMessage()).showAndWait();
            }
        });

        Button refresh = new Button("Refresh count");
        refresh.setOnAction(e -> refreshRowCount());

        Label hint = new Label("""
                Try this: note the row count, back up on the History tab, add a few \
                customers, then restore the backup and press Refresh — the count returns \
                to what it was.""");
        hint.setWrapText(true);
        hint.setStyle("-fx-text-fill: #57606a;");

        HBox controls = new HBox(10, rowCountLabel, addRow, refresh);
        controls.setAlignment(javafx.geometry.Pos.CENTER_LEFT);

        VBox bar = new VBox(6, controls, hint);
        bar.setPadding(new Insets(10));
        bar.setStyle("-fx-background-color: #f6f8fa; -fx-border-color: #d0d7de;"
                + " -fx-border-width: 0 0 1 0;");
        return bar;
    }

    private void refreshRowCount() {
        rowCountLabel.setText("Customers in the database: " + database.countRows() + "   ");
    }

    @Override
    public void stop() {
        // Shuts down the scheduler and the worker pool, and flushes the catalog.
        if (manager != null) {
            manager.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
