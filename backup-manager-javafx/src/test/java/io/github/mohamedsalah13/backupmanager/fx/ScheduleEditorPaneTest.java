package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.RadioButton;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static io.github.mohamedsalah13.backupmanager.fx.FxBackupServiceTest.ENGLISH;
import static org.assertj.core.api.Assertions.assertThat;

/** The editor keeps a schedule's catch-up of a missed run (#16), and lets the user change it. */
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
