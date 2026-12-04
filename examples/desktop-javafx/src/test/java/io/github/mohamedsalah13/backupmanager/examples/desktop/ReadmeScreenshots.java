package io.github.mohamedsalah13.backupmanager.examples.desktop;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings.Destination;
import io.github.mohamedsalah13.backupmanager.core.settings.InMemorySecretStore;
import io.github.mohamedsalah13.backupmanager.fx.BackupDashboardPane;
import io.github.mohamedsalah13.backupmanager.fx.BackupHistoryPane;
import io.github.mohamedsalah13.backupmanager.fx.BackupMessages;
import io.github.mohamedsalah13.backupmanager.fx.BackupSettingsPane;
import io.github.mohamedsalah13.backupmanager.fx.FxBackupService;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.TabPane;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.transform.Transform;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Writes the README's screenshots, {@code docs/screenshots/en} and {@code docs/screenshots/ar}:
 * the library's own panes over this example's jobs, each shown in a window off the screen and
 * pictured once JavaFX has laid it out, as the application would show it. It needs a desktop,
 * so it runs only when asked, from the repository root:
 * <pre>
 *   mvn -pl examples/desktop-javafx -am test -Dtest=ReadmeScreenshots -Dsurefire.failIfNoSpecifiedTests=false -Dscreenshots=true
 * </pre>
 * Run it again when a pane changes, so the pictures do not drift from the code.
 */
@EnabledIfSystemProperty(named = "screenshots", matches = "true")
class ReadmeScreenshots {

    private static final Path OUT = Path.of("../../docs/screenshots").toAbsolutePath().normalize();
    /** Drawn at twice the size, so the pictures stay sharp on a high-density screen. */
    private static final double SCALE = 2;
    /** Pulses to wait after a window is shown: CSS, layout, then whatever a skin laid out late. */
    private static final int PULSES = 6;

    @TempDir
    Path root;

    private BackupManager manager;

    @BeforeAll
    static void startFx() {
        System.setProperty("java.awt.headless", "true");
        try {
            Platform.startup(() -> { });
        } catch (IllegalStateException alreadyRunning) {
            // Started by an earlier test class in this JVM.
        }
        Platform.setImplicitExit(false);
    }

    @BeforeEach
    void backUpTheExample() throws Exception {
        DemoDatabase database = new DemoDatabase(root.resolve("app/customers.db"));
        database.createIfMissing();
        Path documents = Files.createDirectories(root.resolve("app/documents"));
        Files.writeString(documents.resolve("notes.txt"), "Covered by the documents job.\n");

        manager = DemoBackupSetup.createManager(root, database.getFile(), documents, "screenshots");
        // A short history: the database twice, with a customer added between, and the documents.
        manager.backupNow(DemoBackupSetup.DATABASE_JOB);
        Thread.sleep(1100);
        database.addCustomer("Added between the two backups");
        BackupRecord latest = manager.backupNow(DemoBackupSetup.DATABASE_JOB);
        manager.backupNow("documents");
        manager.testRestore(latest.getId(), null);
        manager.start();
    }

    @AfterEach
    void close() {
        if (manager != null) {
            manager.close();
        }
    }

    @Test
    void inEnglishAndInArabic() throws Exception {
        for (String language : List.of("en", "ar")) {
            BackupMessages messages = BackupMessages.forLocale(Locale.forLanguageTag(language));
            Path folder = Files.createDirectories(OUT.resolve(language));

            BackupDashboardPane dashboard = onFx(() -> new BackupDashboardPane(manager, messages));
            write(dashboard, 760, 0, folder.resolve("01-overview.png"));
            onFx(() -> {
                dashboard.stopRefreshing();
                return null;
            });

            write(onFx(() -> new BackupHistoryPane(new FxBackupService(manager, messages))),
                    1240, 300, folder.resolve("02-history.png"));

            // The password is saved, so the pane shows it as kept, not as missing.
            BackupSettings example = exampleSettings();
            InMemorySecretStore secrets = new InMemorySecretStore();
            example.changePassword(secrets, "screenshots".toCharArray());
            write(onFx(() -> new BackupSettingsPane(example, secrets, messages)),
                    1000, 480, folder.resolve("03-settings.png"));
            write(onFx(() -> {
                BackupSettingsPane settings = new BackupSettingsPane(example, secrets, messages);
                ((TabPane) settings.getChildren().get(0)).getSelectionModel().select(3);
                return settings;
            }), 1000, 520, folder.resolve("04-schedule.png"));
        }
    }

    /**
     * What a user might have set: a folder and a network share, encrypted, the example's
     * retention and schedule. The paths are examples, so no machine's own folders show.
     */
    private static BackupSettings exampleSettings() {
        return DemoBackupSetup.defaultSettings(Path.of("D:\\Backups"))
                .withDestinations(List.of(
                        Destination.create("local", "local", Map.of("path", "D:\\Backups\\customers")),
                        Destination.create("local", "nas", Map.of("path", "\\\\nas\\backups\\customers"))));
    }

    /** {@code height} 0 is as tall as the pane wants at that width. */
    private static void write(Parent pane, double width, double height, Path file) throws Exception {
        Stage stage = onFx(() -> {
            StackPane root = new StackPane(pane);
            double tall = height > 0 ? height : naturalHeight(root, width);
            Stage window = new Stage(StageStyle.UNDECORATED);
            window.setScene(new Scene(root, width, tall, Color.WHITE));
            // Shown, so pulses lay it out as they would on screen, but where no one sees it.
            window.setOpacity(0);
            window.setX(-20_000);
            window.setY(-20_000);
            window.show();
            return window;
        });
        awaitPulses();
        onFx(() -> {
            try {
                Parent root = stage.getScene().getRoot();
                SnapshotParameters parameters = new SnapshotParameters();
                parameters.setFill(Color.WHITE);
                parameters.setTransform(Transform.scale(SCALE, SCALE));
                WritableImage image = root.snapshot(parameters, null);

                int w = (int) image.getWidth();
                int h = (int) image.getHeight();
                int[] pixels = new int[w * h];
                image.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), pixels, 0, w);
                BufferedImage png = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                png.setRGB(0, 0, w, h, pixels, 0, w);
                ImageIO.write(png, "png", file.toFile());
            } finally {
                stage.hide();
            }
            return null;
        });
    }

    /** The height {@code root} asks for at {@code width}, measured in a scene of its own. */
    private static double naturalHeight(Parent root, double width) {
        Scene probe = new Scene(root, width, 2000);
        for (int pass = 0; pass < 4; pass++) {
            root.applyCss();
            root.layout();
        }
        double tall = Math.ceil(root.prefHeight(width));
        probe.setRoot(new StackPane());
        return tall;
    }

    private static void awaitPulses() throws InterruptedException {
        CountDownLatch pulses = new CountDownLatch(PULSES);
        AnimationTimer timer = new AnimationTimer() {
            @Override
            public void handle(long now) {
                pulses.countDown();
            }
        };
        Platform.runLater(timer::start);
        if (!pulses.await(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("JavaFX ran no pulse in 30 seconds");
        }
        Platform.runLater(timer::stop);
    }

    private static <T> T onFx(Callable<T> action) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(action.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return result.get(60, TimeUnit.SECONDS);
    }
}
