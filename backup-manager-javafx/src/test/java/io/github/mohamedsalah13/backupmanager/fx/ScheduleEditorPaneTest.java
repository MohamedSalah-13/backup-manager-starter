package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.CheckBox;
import javafx.scene.control.RadioButton;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Region;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.DayOfWeek;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.github.mohamedsalah13.backupmanager.fx.FxBackupServiceTest.ENGLISH;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The editor keeps a schedule's catch-up of a missed run (#16), and lets the user change it; it
 * reopens a schedule in the form it was made in, and lays every control out at its full width.
 */
@Timeout(60)
class ScheduleEditorPaneTest {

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
    void editingKeepsTheCatchUpOfTheScheduleItStartedFrom() throws Exception {
        onFx(() -> {
            ScheduleEditorPane pane = new ScheduleEditorPane(
                    Schedule.dailyAt(2, 30).catchUpIfMissed(Duration.ofMinutes(5)), ENGLISH);

            assertThat(catchUpBox(pane).isSelected()).isTrue();
            assertThat(pane.getSchedule().getCatchUpDelay()).isEqualTo(Duration.ofMinutes(5));

            radio(pane, "Every").setSelected(true);
            assertThat(pane.getSchedule().getKind()).isEqualTo(Schedule.Kind.FIXED_INTERVAL);
            assertThat(pane.getSchedule().getCatchUpDelay()).isEqualTo(Duration.ofMinutes(5));
            return null;
        });
    }

    @Test
    void theCheckBoxTurnsCatchingUpOffAndOn() throws Exception {
        onFx(() -> {
            ScheduleEditorPane pane = new ScheduleEditorPane(
                    Schedule.dailyAt(2, 30).catchUpIfMissed(Duration.ofMinutes(5)), ENGLISH);

            catchUpBox(pane).setSelected(false);
            assertThat(pane.getSchedule().isCatchUpIfMissed()).isFalse();

            catchUpBox(pane).setSelected(true);
            assertThat(pane.getSchedule().getCatchUpDelay()).isEqualTo(Duration.ofMinutes(5));
            return null;
        });
    }

    @Test
    void aManualScheduleHasNothingToCatchUp() throws Exception {
        onFx(() -> {
            ScheduleEditorPane pane = new ScheduleEditorPane(Schedule.manual(), ENGLISH);
            assertThat(catchUpBox(pane).isDisabled()).isTrue();

            radio(pane, "Daily").setSelected(true);
            assertThat(catchUpBox(pane).isDisabled()).isFalse();
            catchUpBox(pane).setSelected(true);
            assertThat(pane.getSchedule().getCatchUpDelay()).isEqualTo(Schedule.DEFAULT_CATCH_UP_DELAY);

            radio(pane, "Manual only").setSelected(true);
            assertThat(pane.getSchedule().isAutomatic()).isFalse();
            assertThat(pane.getSchedule().isCatchUpIfMissed()).isFalse();
            assertThat(catchUpBox(pane).isDisabled()).isTrue();
            return null;
        });
    }

    @Test
    void aScheduleThatDoesNotCatchUpStaysThatWay() throws Exception {
        onFx(() -> {
            ScheduleEditorPane pane = new ScheduleEditorPane(Schedule.every(Duration.ofHours(6)), ENGLISH);

            assertThat(catchUpBox(pane).isSelected()).isFalse();
            assertThat(pane.getSchedule().isCatchUpIfMissed()).isFalse();
            return null;
        });
    }

    /**
     * The grid's wrapping error label gives it a horizontal content bias, and a node spanning
     * columns was then laid out at its minimum width: the cron field 14 pixels wide, the time
     * and the day cut to "...".
     */
    @Test
    void everyControlGetsTheWidthItAsksFor() throws Exception {
        onFx(() -> {
            ScheduleEditorPane pane = new ScheduleEditorPane(Schedule.dailyAt(2, 30), ENGLISH);
            new Scene(pane, 800, 600);
            pane.applyCss();
            pane.layout();

            GridPane grid = (GridPane) pane.getChildren().stream()
                    .filter(GridPane.class::isInstance).findFirst().orElseThrow();
            for (Node node : grid.getChildren()) {
                Region region = (Region) node;
                assertThat(region.getWidth())
                        .as("width of %s in row %s", region, GridPane.getRowIndex(region))
                        .isGreaterThanOrEqualTo(Math.floor(region.prefWidth(-1)));
            }
            return null;
        });
    }

    /** {@link Schedule#dailyAt} and {@link Schedule#weeklyOn} are cron; they reopen as made. */
    @Test
    void aDailyOrWeeklyScheduleReopensAsDailyOrWeekly() throws Exception {
        onFx(() -> {
            Schedule daily = Schedule.dailyAt(2, 30);
            ScheduleEditorPane dailyPane = new ScheduleEditorPane(daily, ENGLISH);
            assertThat(radio(dailyPane, "Daily").isSelected()).isTrue();
            assertThat(dailyPane.getSchedule().getCron()).isEqualTo(daily.getCron());

            for (DayOfWeek day : DayOfWeek.values()) {
                Schedule weekly = Schedule.weeklyOn(day, 23, 5);
                ScheduleEditorPane weeklyPane = new ScheduleEditorPane(weekly, ENGLISH);
                assertThat(radio(weeklyPane, "Weekly").isSelected()).as("%s", day).isTrue();
                assertThat(weeklyPane.getSchedule().getCron()).as("%s", day).isEqualTo(weekly.getCron());
            }
            return null;
        });
    }

    @Test
    void anyOtherCronStaysAnExpression() throws Exception {
        onFx(() -> {
            for (String expression : List.of("0 15 */2 * * *", "0 30 2 1 * *", "0 30 2 * * MON-FRI",
                    "30 30 2 * * *", "30 2 * * *")) {
                ScheduleEditorPane pane = new ScheduleEditorPane(Schedule.cron(expression), ENGLISH);
                assertThat(radio(pane, "Cron expression").isSelected()).as(expression).isTrue();
                assertThat(pane.getSchedule().getCron()).as(expression).isEqualTo(expression);
            }
            return null;
        });
    }

    private static CheckBox catchUpBox(ScheduleEditorPane pane) {
        return (CheckBox) pane.lookupAll(".check-box").stream()
                .filter(node -> ((CheckBox) node).getText().startsWith("Make up a run missed"))
                .findFirst().orElseThrow();
    }

    private static RadioButton radio(ScheduleEditorPane pane, String text) {
        for (Node node : pane.lookupAll(".radio-button")) {
            if (((RadioButton) node).getText().equals(text)) {
                return (RadioButton) node;
            }
        }
        throw new AssertionError("No radio button '" + text + "'");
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
}
