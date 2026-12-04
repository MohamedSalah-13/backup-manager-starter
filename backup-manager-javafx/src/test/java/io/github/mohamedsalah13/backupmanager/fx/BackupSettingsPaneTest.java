package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings.Destination;
import io.github.mohamedsalah13.backupmanager.core.settings.InMemorySecretStore;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.TitledPane;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static io.github.mohamedsalah13.backupmanager.fx.FxBackupServiceTest.ENGLISH;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The settings screen (#19): what it refuses, what Save writes and where, and the connection test,
 * through its own controls on a headless platform.
 */
@Timeout(60)
class BackupSettingsPaneTest {

    @TempDir
    Path temp;

    private final InMemorySecretStore secrets = new InMemorySecretStore();

    @BeforeAll
    static void startFx() {
        try {
            Platform.startup(() -> { });
        } catch (IllegalStateException alreadyRunning) {
            // Started by an earlier test class in this JVM.
        }
        Platform.setImplicitExit(false);
    }

    @Test
    void newSettingsAskForADestinationAndSaveWaits() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(BackupSettings.create(), secrets, ENGLISH);

            assertThat(pane.getProblems()).containsExactly("Add at least one destination.");
            assertThat(button(pane, "settings-save").isDisabled()).isTrue();
            assertThat(label(pane, "settings-status").getText()).isEqualTo("Add at least one destination.");
            return null;
        });
    }

    @Test
    void aFolderAddedAndSavedReachesTheHandlerWithTheEncryptionPasswordOnlyInTheStore() throws Exception {
        Path folder = temp.resolve("backups");
        AtomicReference<BackupSettings> handed = new AtomicReference<>();
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(BackupSettings.create(), secrets, ENGLISH);
            pane.setOnSave(handed::set);

            add(pane, "local");
            field(pane, "settings-field-path").setText(folder.toString());
            checkBox(pane, "settings-encrypt").setSelected(true);
            assertThat(visible(label(pane, "settings-encryption-warning"))).isTrue();
            field(pane, "settings-password").setText("correct horse");
            field(pane, "settings-repeat").setText("correct horse");
            assertThat(pane.getProblems()).isEmpty();

            button(pane, "settings-save").fire();

            assertThat(label(pane, "settings-status").getText()).isEqualTo("The settings are saved.");
            assertThat(field(pane, "settings-password").getText()).isEmpty();
            assertThat(pane.getProblems()).as("the saved password counts").isEmpty();
            return null;
        });

        BackupSettings settings = handed.get();
        assertThat(settings.getDestinations()).singleElement().satisfies(destination -> {
            assertThat(destination.type()).isEqualTo("local");
            assertThat(destination.name()).isEqualTo("local");
            assertThat(destination.options()).containsEntry("path", folder.toString());
        });
        assertThat(settings.isEncrypted()).isTrue();
        assertThat(settings.toJson()).doesNotContain("correct horse");
        assertThat(secrets.get(settings.passwordKey())).map(String::new).contains("correct horse");
    }

    @Test
    void aSecretTypedInGoesToTheStoreAndThenShowsAsSaved() throws Exception {
        BackupSettings saved = onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(BackupSettings.create(), secrets, ENGLISH);
            add(pane, TestVaultType.ID);
            field(pane, "settings-field-folder").setText(temp.toString());
            assertThat(pane.getProblems()).containsExactly("test-vault needs: Token.");
            field(pane, "settings-field-token").setText("open sesame");

            BackupSettings settings = pane.save();

            TextInputControl token = field(pane, "settings-field-token");
            assertThat(token.getText()).isEmpty();
            assertThat(token.getPromptText()).isEqualTo("Saved. Type a new one to replace it.");
            assertThat(pane.getProblems()).isEmpty();
            return settings;
        });

        Destination vault = saved.getDestinations().get(0);
        assertThat(secrets.get(saved.secretKey(vault, "token"))).map(String::new).contains("open sesame");
        assertThat(saved.toJson()).doesNotContain("open sesame");
    }

    @Test
    void aNewPasswordKeepsTheOneItReplacesAndSaysSo() throws Exception {
        BackupSettings initial = BackupSettings.create().withDestinations(List.of(local())).withEncrypted(true);
        initial.changePassword(secrets, "old".toCharArray());

        BackupSettings saved = onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(initial, secrets, ENGLISH);
            assertThat(pane.getProblems()).isEmpty();
            assertThat(visible(label(pane, "settings-encryption-note"))).isFalse();

            field(pane, "settings-password").setText("new");
            field(pane, "settings-repeat").setText("new");
            assertThat(label(pane, "settings-encryption-note").getText())
                    .startsWith("The backups already made keep the password they were made with.");
            return pane.save();
        });

        assertThat(secrets.get(saved.passwordKey())).map(String::new).contains("new");
        assertThat(saved.earlierPasswords(secrets)).extracting(String::new).containsExactly("old");
    }

    @Test
    void turningEncryptionOffKeepsThePasswordAndSaysTheEncryptedBackupsStillRestore() throws Exception {
        BackupSettings initial = BackupSettings.create().withDestinations(List.of(local())).withEncrypted(true);
        initial.changePassword(secrets, "kept".toCharArray());

        BackupSettings saved = onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(initial, secrets, ENGLISH);
            checkBox(pane, "settings-encrypt").setSelected(false);

            assertThat(visible(label(pane, "settings-encryption-warning"))).isFalse();
            assertThat(label(pane, "settings-encryption-note").getText())
                    .startsWith("New backups will not be encrypted.");
            return pane.save();
        });

        assertThat(saved.isEncrypted()).isFalse();
        assertThat(saved.hasPassword(secrets)).isTrue();
    }

    @Test
    void encryptionNeedsAPasswordTypedTheSameTwice() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(
                    BackupSettings.create().withDestinations(List.of(local())), secrets, ENGLISH);
            checkBox(pane, "settings-encrypt").setSelected(true);
            assertThat(pane.getProblems()).containsExactly("Enter a password to encrypt the backups.");

            field(pane, "settings-password").setText("one");
            field(pane, "settings-repeat").setText("two");
            assertThat(pane.getProblems()).containsExactly("The two passwords are not the same.");
            assertThat(button(pane, "settings-save").isDisabled()).isTrue();

            field(pane, "settings-repeat").setText("one");
            assertThat(pane.getProblems()).isEmpty();
            return null;
        });
    }

    @Test
    void removingADestinationForgetsItsSecretsWhenSaved() throws Exception {
        Destination vault = Destination.create(TestVaultType.ID, "vault", Map.of("folder", temp.toString()));
        BackupSettings initial = BackupSettings.create().withDestinations(List.of(vault));
        secrets.put(initial.secretKey(vault, "token"), "open sesame".toCharArray());

        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(initial, secrets, ENGLISH);
            assertThat(pane.getProblems()).as("the saved token counts").isEmpty();

            button(pane, "settings-remove").fire();
            assertThat(pane.getProblems()).containsExactly("Add at least one destination.");
            add(pane, "local");
            field(pane, "settings-field-path").setText(temp.resolve("backups").toString());
            pane.save();
            return null;
        });

        assertThat(secrets.get(initial.secretKey(vault, "token"))).isEmpty();
    }

    @Test
    void aSaveThatFailsForgetsNoSecretAndKeepsTheSettingsSavedBefore() throws Exception {
        Destination vault = Destination.create(TestVaultType.ID, "vault", Map.of("folder", temp.toString()));
        BackupSettings initial = BackupSettings.create().withDestinations(List.of(vault));
        String token = initial.secretKey(vault, "token");
        secrets.put(token, "open sesame".toCharArray());
        AtomicReference<String> failure = new AtomicReference<>("The disk is full");

        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(initial, secrets, ENGLISH);
            pane.setOnSave(settings -> {
                if (failure.get() != null) {
                    throw new IOException(failure.get());
                }
            });
            button(pane, "settings-remove").fire();
            add(pane, "local");
            field(pane, "settings-field-path").setText(temp.resolve("backups").toString());

            button(pane, "settings-save").fire();

            assertThat(label(pane, "settings-status").getText()).isEqualTo("Not saved: The disk is full");
            assertThat(secrets.get(token)).as("the settings still saved name the vault").isPresent();
            assertThat(visible(label(pane, "settings-destinations-note")))
                    .as("the vault is still among the settings saved").isTrue();

            failure.set(null);
            button(pane, "settings-save").fire();

            assertThat(label(pane, "settings-status").getText()).isEqualTo("The settings are saved.");
            assertThat(secrets.get(token)).isEmpty();
            assertThat(visible(label(pane, "settings-destinations-note"))).isFalse();
            return null;
        });
    }

    @Test
    void aCronExpressionNotValidStopsSaveInsteadOfSavingTheScheduleBefore() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(
                    BackupSettings.create().withDestinations(List.of(local())), secrets, ENGLISH);
            radio(pane, "Cron expression").setSelected(true);
            TextField cron = nodes(pane, TextField.class).filter(f -> "0 0 2 * * *".equals(f.getText()))
                    .findFirst().orElseThrow();

            cron.setText("every night");
            assertThat(pane.getProblems()).containsExactly("Schedule tab: Not a valid cron expression yet");
            assertThat(button(pane, "settings-save").isDisabled()).isTrue();

            cron.setText("0 0 3 * * *");
            assertThat(pane.getProblems()).isEmpty();
            assertThat(pane.currentSettings().getSchedule().orElseThrow().getCron()).isEqualTo("0 0 3 * * *");
            return null;
        });
    }

    @Test
    void renamingOrRemovingASavedDestinationWarnsThatItsBackupsAreFoundByItsName() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(
                    BackupSettings.create().withDestinations(List.of(local())), secrets, ENGLISH);
            Label note = label(pane, "settings-destinations-note");
            assertThat(visible(note)).isFalse();

            field(pane, "settings-name").setText("usb");
            assertThat(visible(note)).isTrue();
            assertThat(note.getText()).startsWith("Backups already stored at disk are restored through"
                    + " a destination of that name.");
            assertThat(pane.getProblems()).as("a warning, not a problem").isEmpty();

            field(pane, "settings-name").setText("disk");
            assertThat(visible(note)).isFalse();

            button(pane, "settings-remove").fire();
            assertThat(visible(note)).isTrue();
            return null;
        });
    }

    @Test
    void testConnectionWritesReadsAndDeletesAFileOffTheFxThread() throws Exception {
        Path folder = temp.resolve("backups");
        BackupSettings initial = BackupSettings.create()
                .withDestinations(List.of(Destination.local("disk", folder)));
        BackupSettingsPane pane = onFx(() -> new BackupSettingsPane(initial, secrets, ENGLISH));

        onFx(() -> {
            button(pane, "settings-test").fire();
            assertThat(pane.testingProperty().get()).isTrue();
            assertThat(button(pane, "settings-test").isDisabled()).isTrue();
            return null;
        });
        waitFor(() -> onFx(() -> !pane.testingProperty().get()));

        String result = onFx(() -> label(pane, "settings-test-result").getText());
        assertThat(result).startsWith("Connected: a test file was written, read back and deleted.")
                .contains("Free space: ");
        try (Stream<Path> left = Files.list(folder)) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    void aFailedTestSaysWhichStepFailed() throws Exception {
        Path notAFolder = Files.writeString(temp.resolve("backups"), "a file");
        BackupSettingsPane pane = onFx(() -> new BackupSettingsPane(BackupSettings.create()
                .withDestinations(List.of(Destination.local("disk", notAFolder))), secrets, ENGLISH));

        onFx(() -> {
            button(pane, "settings-test").fire();
            return null;
        });
        waitFor(() -> onFx(() -> !pane.testingProperty().get()));

        assertThat(onFx(() -> label(pane, "settings-test-result").getText()))
                .startsWith("Could not connect: ").contains("not a directory");
    }

    @Test
    void aDestinationWhoseModuleIsMissingIsKeptAsItIsAndNamed() throws Exception {
        Destination dropbox = Destination.create("dropbox", "cloud", Map.of("rootPath", "/erp"));
        BackupSettings initial = BackupSettings.create().withDestinations(List.of(dropbox, local()));

        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(initial, secrets, ENGLISH);

            assertThat(pane.getProblems()).containsExactly("cloud needs the module backup-manager-storage-dropbox.");
            assertThat(button(pane, "settings-test").isDisabled()).isTrue();
            assertThat(pane.currentSettings().getDestinations()).contains(dropbox);
            return null;
        });
    }

    @Test
    void twoDestinationsMayNotShareAName() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(
                    BackupSettings.create().withDestinations(List.of(local())), secrets, ENGLISH);
            add(pane, "local");
            field(pane, "settings-field-path").setText(temp.resolve("copy").toString());
            field(pane, "settings-name").setText("disk");

            assertThat(pane.getProblems()).containsExactly("Two destinations are named disk.");
            return null;
        });
    }

    @Test
    void retentionAndScheduleAreInTheSettingsEvenANumberNotYetConfirmed() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(
                    BackupSettings.create().withDestinations(List.of(local())), secrets, ENGLISH);
            spinner(pane, "settings-retention-keepLast").getEditor().setText("9");
            spinner(pane, "settings-retention-maxAge").getValueFactory().setValue(30);
            radio(pane, "Daily").setSelected(true);

            BackupSettings settings = pane.currentSettings();
            assertThat(settings.getRetention().getKeepLast()).isEqualTo(9);
            assertThat(settings.getRetention().getMaxAge()).isEqualTo(Duration.ofDays(30));
            assertThat(settings.getRetention().getMinimumKept()).isEqualTo(1);
            assertThat(settings.getSchedule().orElseThrow().getCron()).isEqualTo("0 30 2 * * *");
            return null;
        });
    }

    @Test
    void aHandlerThatFailsIsShown() throws Exception {
        onFx(() -> {
            BackupSettingsPane pane = new BackupSettingsPane(
                    BackupSettings.create().withDestinations(List.of(local())), secrets, ENGLISH);
            pane.setOnSave(settings -> {
                throw new IOException("The disk is full");
            });

            button(pane, "settings-save").fire();

            assertThat(label(pane, "settings-status").getText()).isEqualTo("Not saved: The disk is full");
            return null;
        });
    }

    // ---------------------------------------------------------------- helpers

    private Destination local() {
        return Destination.local("disk", temp.resolve("backups"));
    }

    private static void add(BackupSettingsPane pane, String typeId) {
        MenuButton add = nodes(pane, MenuButton.class).filter(b -> "settings-add".equals(b.getId()))
                .findFirst().orElseThrow();
        MenuItem item = add.getItems().stream().filter(i -> ("settings-add-" + typeId).equals(i.getId()))
                .findFirst().orElseThrow();
        item.fire();
    }

    private static boolean visible(Node node) {
        return node.isVisible() && node.isManaged();
    }

    static Button button(Node root, String id) {
        return byId(root, id, Button.class);
    }

    static Label label(Node root, String id) {
        return byId(root, id, Label.class);
    }

    static TextInputControl field(Node root, String id) {
        return byId(root, id, TextInputControl.class);
    }

    static CheckBox checkBox(Node root, String id) {
        return byId(root, id, CheckBox.class);
    }

    @SuppressWarnings("unchecked")
    static Spinner<Integer> spinner(Node root, String id) {
        return byId(root, id, Spinner.class);
    }

    static RadioButton radio(Node root, String text) {
        return nodes(root, RadioButton.class).filter(r -> text.equals(r.getText())).findFirst().orElseThrow();
    }

    static ListView<?> list(Node root, String id) {
        return byId(root, id, ListView.class);
    }

    static <T extends Node> T byId(Node root, String id, Class<T> type) {
        return nodes(root, type).filter(node -> id.equals(node.getId())).findFirst()
                .orElseThrow(() -> new AssertionError("No " + type.getSimpleName() + " #" + id));
    }

    /** Every node under {@code root}, the content of tabs, scroll panes and titled panes included. */
    static <T extends Node> Stream<T> nodes(Node root, Class<T> type) {
        Stream<Node> below;
        if (root instanceof TabPane tabs) {
            below = tabs.getTabs().stream().map(Tab::getContent).filter(Objects::nonNull);
        } else if (root instanceof ScrollPane scroll) {
            below = Stream.ofNullable(scroll.getContent());
        } else if (root instanceof TitledPane titled) {
            below = Stream.ofNullable(titled.getContent());
        } else if (root instanceof Parent parent) {
            below = parent.getChildrenUnmodifiable().stream();
        } else {
            below = Stream.empty();
        }
        return Stream.concat(Stream.of(root), below.flatMap(child -> nodes(child, Node.class)))
                .filter(type::isInstance).map(type::cast);
    }

    static <T> T onFx(Callable<T> action) throws Exception {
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
}
