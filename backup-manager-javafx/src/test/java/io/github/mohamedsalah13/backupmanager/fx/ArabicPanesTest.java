package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.InMemorySecretStore;
import io.github.mohamedsalah13.backupmanager.core.settings.LocalDestinationType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import javafx.application.Platform;
import javafx.geometry.NodeOrientation;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.text.Bidi;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The panes and the service in Arabic (#15): their words, their direction, and the parts that
 * stay left to right because that is how they are written.
 */
@Timeout(60)
class ArabicPanesTest {

    private static final String JOB = "erp";
    private static final BackupMessages ARABIC = BackupMessages.forLocale(Locale.forLanguageTag("ar"));
    /** U+200E LEFT-TO-RIGHT MARK. */
    private static final char LRM = 0x200E;

    @TempDir
    Path temp;

    private FxBackupServiceTest.GatedSource source;
    private BackupManager manager;
    private FxBackupService service;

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
        source = new FxBackupServiceTest.GatedSource();
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .job(BackupJob.builder(JOB)
                        .source(source)
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .maxRetries(0)
                        .build())
                .build();
        service = onFx(() -> new FxBackupService(manager, ARABIC));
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
    void theStatusLineFollowsABackupInArabic() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        onFx(() -> {
            seen.add(service.statusMessageProperty().get());
            service.statusMessageProperty().addListener((obs, old, now) -> seen.add(now));
            return null;
        });
        source.hold();

        CompletableFuture<BackupRecord> done = new CompletableFuture<>();
        onFx(() -> service.backup(JOB, null, done::complete, done::completeExceptionally));
        source.awaitDump();
        waitFor(() -> onFx(() -> service.statusMessageProperty().get().startsWith("قراءة المصدر — قراءة ")));
        source.release();
        done.get(20, TimeUnit.SECONDS);
        waitFor(() -> onFx(() -> "اكتمل النسخ الاحتياطي".equals(service.statusMessageProperty().get())));

        assertThat(seen).first().isEqualTo("جاهز");
        assertThat(seen).contains("بدء النسخ الاحتياطي");
        assertThat(seen).as("no English step reached the status line")
                .noneMatch(text -> text.matches(".*\\b(Reading|Read|Storing|Validating|Verifying|Backup)\\b.*"));
    }

    @Test
    void theHistoryIsInArabicRightToLeftAndSortsByValue() throws Exception {
        BackupRecord record = backup();

        BackupHistoryPane pane = onFx(() -> show(new BackupHistoryPane(service)));
        waitFor(() -> onFx(() -> !pane.getTable().getItems().isEmpty()));

        onFx(() -> {
            assertThat(pane.getEffectiveNodeOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
            assertThat(pane.getTable().getColumns().stream().map(TableColumn::getText).toList())
                    .containsExactly("المهمة", "وقت النسخ", "الحالة", "الحجم", "المدة", "محفوظة على",
                            "اختبار الاستعادة", "التفاصيل");
            assertThat(texts(pane, Button.class)).contains("انسخ الآن", "استعادة…", "تحقق", "حذف", "إلغاء", "تحديث");
            assertThat(texts(pane, Label.class)).contains("نسخة واحدة");

            // The date, size and duration columns hold values, so they sort as values do.
            List<TableColumn<BackupRecord, ?>> columns = pane.getTable().getColumns();
            assertThat(columns.get(1).getCellData(0)).isEqualTo(record.getStartedAt());
            assertThat(columns.get(3).getCellData(0)).isEqualTo(record.getStoredSize());
            assertThat(columns.get(4).getCellData(0)).isInstanceOf(Duration.class);
            assertThat(columns.get(6).getCellData(0)).as("not tested yet").isNull();
            assertThat((String) columns.get(7).getCellData(0)).startsWith("كاملة");
            return null;
        });
        waitFor(() -> onFx(() -> texts(pane, javafx.scene.control.Labeled.class).contains("ناجحة")));

        manager.testRestore(record.getId(), RestoreTest.Method.READ, ProgressCallback.NOOP);
        waitFor(() -> onFx(() -> pane.getTable().getColumns().get(6).getCellData(0) instanceof RestoreTest));
        waitFor(() -> onFx(() -> texts(pane, javafx.scene.control.Labeled.class).stream()
                .anyMatch(text -> text.startsWith("نجح في "))));
    }

    @Test
    void theDashboardIsInArabicRightToLeft() throws Exception {
        backup();

        BackupDashboardPane pane = onFx(() -> show(new BackupDashboardPane(manager, ARABIC)));

        onFx(() -> {
            assertThat(pane.getEffectiveNodeOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
            assertThat(((TitledPane) pane.getChildren().get(0)).getText()).isEqualTo("مهام النسخ الاحتياطي");
            assertThat(texts(pane, Label.class))
                    .contains("المهمة", "آخر تشغيل", "النتيجة", "التشغيل التالي", "النسخ", "ناجحة", "يدوي", "١")
                    .anyMatch(text -> text.startsWith("إجمالي المحفوظ: ") && text.endsWith(" بايت"));
            pane.stopRefreshing();
            return null;
        });
    }

    @Test
    void theScheduleEditorIsInArabicWithTheCronAndTheTimeLeftToRight() throws Exception {
        ScheduleEditorPane pane = onFx(() -> show(new ScheduleEditorPane(Schedule.manual(), ARABIC)));

        onFx(() -> {
            assertThat(pane.getEffectiveNodeOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
            assertThat(texts(pane, RadioButton.class))
                    .containsExactly("يدويًا فقط", "يوميًا", "أسبوعيًا", "كل", "تعبير Cron");

            TextField cron = nodes(pane, TextField.class).filter(f -> f.getText().startsWith("0 0 2"))
                    .findFirst().orElseThrow();
            assertThat(cron.getEffectiveNodeOrientation()).isEqualTo(NodeOrientation.LEFT_TO_RIGHT);
            Spinner<?> hour = nodes(pane, Spinner.class).findFirst().orElseThrow();
            assertThat(hour.getParent().getEffectiveNodeOrientation())
                    .as("hours, then minutes").isEqualTo(NodeOrientation.LEFT_TO_RIGHT);

            ComboBox<DayOfWeek> days = combo(pane, DayOfWeek.SUNDAY);
            assertThat(days.getConverter().toString(DayOfWeek.SUNDAY)).isEqualTo("الأحد");

            // Units are values, so choosing one in Arabic still gives the right interval.
            radio(pane, "كل").setSelected(true);
            ComboBox<ChronoUnit> units = combo(pane, ChronoUnit.DAYS);
            assertThat(units.getConverter().toString(ChronoUnit.DAYS)).isEqualTo("أيام");
            units.setValue(ChronoUnit.DAYS);
            assertThat(pane.getSchedule().getInterval()).isEqualTo(Duration.ofDays(60));
            return null;
        });
    }

    @Test
    void theSettingsAreInArabicWithPathsAndPasswordsLeftToRight() throws Exception {
        BackupSettings settings = BackupSettings.create()
                .withDestinations(List.of(BackupSettings.Destination.local("disk", temp.resolve("backups"))));
        BackupSettingsPane pane = onFx(() -> show(new BackupSettingsPane(settings, new InMemorySecretStore(), ARABIC)));

        onFx(() -> {
            assertThat(pane.getEffectiveNodeOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
            TabPane tabs = nodes(pane, TabPane.class).findFirst().orElseThrow();
            assertThat(tabs.getTabs()).extracting(Tab::getText)
                    .containsExactly("الوجهات", "التشفير", "الاحتفاظ بالنسخ", "الجدولة");
            assertThat(BackupSettingsPaneTest.button(pane, "settings-save").getText()).isEqualTo("حفظ");
            assertThat(BackupSettingsPaneTest.field(pane, "settings-field-path").getEffectiveNodeOrientation())
                    .isEqualTo(NodeOrientation.LEFT_TO_RIGHT);
            assertThat(BackupSettingsPaneTest.field(pane, "settings-password").getEffectiveNodeOrientation())
                    .isEqualTo(NodeOrientation.LEFT_TO_RIGHT);

            BackupSettingsPaneTest.button(pane, "settings-remove").fire();
            assertThat(pane.getProblems()).containsExactly("أضف وجهة واحدة على الأقل.");
            return null;
        });
    }

    @Test
    void aNetworkShareKeepsItsOrderInTheArabicListAndHint() throws Exception {
        String share = "\\\\nas\\backups\\customers";
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(BackupSettings.Destination.create(
                LocalDestinationType.ID, "nas", Map.of(LocalDestinationType.PATH, share))));
        BackupSettingsPane pane = onFx(() -> show(new BackupSettingsPane(settings, new InMemorySecretStore(), ARABIC)));

        onFx(() -> {
            String row = BackupSettingsPaneTest.nodes(pane, ListCell.class)
                    .map(ListCell::getText).filter(Objects::nonNull).findFirst().orElseThrow();
            assertThat(row).isEqualTo("nas · مجلد أو مشاركة على الشبكة · " + LRM + share + LRM);
            assertThat(keepsItsOrder(row, share)).as(row).isTrue();

            String hint = BackupSettingsPaneTest.label(pane, "settings-hint-path").getText();
            assertThat(hint).endsWith(" مثل " + LRM + "\\\\nas\\backups" + LRM);
            assertThat(keepsItsOrder(hint, "\\\\nas\\backups")).as(hint).isTrue();
            return null;
        });
        // What the marks are for: without them the leading \\ takes the direction of the Arabic.
        assertThat(keepsItsOrder("nas · مجلد أو مشاركة على الشبكة · " + share, share)).isFalse();
    }

    @Test
    void thePanesFollowTheMachinesLanguageUnlessToldOtherwise() throws Exception {
        Locale machine = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar"));
            onFx(() -> {
                assertThat(new FxBackupService(manager).statusMessageProperty().get()).isEqualTo("جاهز");
                assertThat(new ScheduleEditorPane().getNodeOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
                BackupDashboardPane dashboard = new BackupDashboardPane(manager);
                assertThat(dashboard.getNodeOrientation()).isEqualTo(NodeOrientation.RIGHT_TO_LEFT);
                dashboard.stopRefreshing();
                return null;
            });
        } finally {
            Locale.setDefault(machine);
        }
    }

    // ---------------------------------------------------------------- helpers

    private BackupRecord backup() throws Exception {
        CompletableFuture<BackupRecord> done = new CompletableFuture<>();
        onFx(() -> service.backup(JOB, null, done::complete, done::completeExceptionally));
        BackupRecord record = done.get(20, TimeUnit.SECONDS);
        waitFor(() -> onFx(() -> !service.runningProperty().get()));
        return record;
    }

    /**
     * True when every character of {@code value} in a right-to-left {@code text} is at one
     * left-to-right level, so it is drawn in the order it is written. {@link Bidi} is what
     * JavaFX's text layout runs to order a line.
     */
    private static boolean keepsItsOrder(String text, String value) {
        int start = text.indexOf(value);
        assertThat(start).as("%s in %s", value, text).isNotNegative();
        Bidi bidi = new Bidi(text, Bidi.DIRECTION_RIGHT_TO_LEFT);
        int level = bidi.getLevelAt(start);
        return level % 2 == 0
                && IntStream.range(start, start + value.length()).allMatch(i -> bidi.getLevelAt(i) == level);
    }

    private static <T extends Parent> T show(T pane) {
        Stage stage = new Stage();
        stage.setScene(new Scene(new VBox(pane), 1000, 700));
        stage.show();
        pane.applyCss();
        pane.layout();
        return pane;
    }

    private static <T extends Node> Stream<T> nodes(Node root, Class<T> type) {
        Stream<Node> self = Stream.of(root);
        Stream<Node> below = root instanceof Parent parent
                ? parent.getChildrenUnmodifiable().stream().flatMap(child -> nodes(child, Node.class))
                : Stream.empty();
        Stream<Node> all = Stream.concat(self, below);
        if (root instanceof javafx.scene.control.ToolBar bar) {
            all = Stream.concat(all, bar.getItems().stream().flatMap(item -> nodes(item, Node.class)));
        }
        if (root instanceof TitledPane titled && titled.getContent() != null) {
            all = Stream.concat(all, nodes(titled.getContent(), Node.class));
        }
        return all.filter(type::isInstance).map(type::cast).distinct();
    }

    private static List<String> texts(Node root, Class<? extends javafx.scene.control.Labeled> type) {
        return nodes(root, type).map(javafx.scene.control.Labeled::getText)
                .filter(text -> text != null).collect(Collectors.toList());
    }

    private static RadioButton radio(Node root, String text) {
        return nodes(root, RadioButton.class).filter(r -> text.equals(r.getText())).findFirst().orElseThrow();
    }

    /** The combo box offering {@code item}, typed by it. */
    @SuppressWarnings("unchecked")
    private static <T> ComboBox<T> combo(Node root, T item) {
        return nodes(root, ComboBox.class).filter(c -> c.getItems().contains(item))
                .findFirst().map(c -> (ComboBox<T>) c).orElseThrow();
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
