package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.schedule.BackupScheduler;
import io.github.mohamedsalah13.backupmanager.core.schedule.CronExpression;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.property.SimpleObjectProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.NodeOrientation;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextField;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Editor for a backup schedule, with a live preview of the next five fire times.
 *
 * <p>The preview is the point of this pane. Cron syntax is easy to get subtly wrong —
 * {@code 0 0 * * *} means hourly in six-field form and daily in five-field form — and
 * seeing the actual dates catches that immediately, rather than a month later when
 * somebody notices the backups are missing.
 *
 * <p>Below the schedule, a check box makes up a run missed while the application was closed
 * (see {@link Schedule#catchUpIfMissed(boolean)}). It starts as the initial schedule has it,
 * and keeps that schedule's catch-up delay.
 *
 * <p>The pane is in the language of its {@link BackupMessages}, laid out right to left for a
 * language written that way. The cron expression and the time of day stay left to right, as
 * they are written.
 */
public class ScheduleEditorPane extends VBox {

    /** What {@link Schedule#dailyAt} makes: seconds, minute, hour. */
    private static final Pattern DAILY = Pattern.compile("0 (\\d{1,2}) (\\d{1,2}) \\* \\* \\*");
    /** What {@link Schedule#weeklyOn} makes, the day from 0 (Sunday) to 6. */
    private static final Pattern WEEKLY = Pattern.compile("0 (\\d{1,2}) (\\d{1,2}) \\? \\* ([0-6])");

    private final BackupMessages messages;
    private final ObjectProperty<Schedule> schedule = new SimpleObjectProperty<>(Schedule.manual());
    private final ReadOnlyStringWrapper problem = new ReadOnlyStringWrapper("");

    private final ToggleGroup modeGroup = new ToggleGroup();
    private final RadioButton manualMode = new RadioButton();
    private final RadioButton dailyMode = new RadioButton();
    private final RadioButton weeklyMode = new RadioButton();
    private final RadioButton intervalMode = new RadioButton();
    private final RadioButton cronMode = new RadioButton();

    private final Spinner<Integer> hourSpinner = new Spinner<>(0, 23, 2);
    private final Spinner<Integer> minuteSpinner = new Spinner<>(0, 59, 30);
    private final ComboBox<DayOfWeek> daySelector = new ComboBox<>();
    private final Spinner<Integer> intervalSpinner = new Spinner<>(1, 720, 60);
    private final ComboBox<ChronoUnit> intervalUnit = new ComboBox<>();
    private final TextField cronField = new TextField("0 0 2 * * *");
    private final Label cronError = new Label();
    private final ListView<String> preview = new ListView<>();
    private final CheckBox catchUp = new CheckBox();
    private Duration catchUpDelay = Schedule.DEFAULT_CATCH_UP_DELAY;

    /** An editor for a manual schedule, in the machine's language. */
    public ScheduleEditorPane() {
        this(Schedule.manual());
    }

    /** An editor in the machine's language; see {@link BackupMessages#forDefaultLocale()}. */
    public ScheduleEditorPane(Schedule initial) {
        this(initial, BackupMessages.forDefaultLocale());
    }

    public ScheduleEditorPane(Schedule initial, BackupMessages messages) {
        this.messages = messages;
        messages.orient(this);
        setSpacing(10);
        setPadding(new Insets(12));

        buildControls();
        applyInitial(initial);
        wireUpdates();
        rebuildSchedule();
    }

    private void buildControls() {
        manualMode.setText(messages.text("schedule.manual"));
        dailyMode.setText(messages.text("schedule.daily"));
        weeklyMode.setText(messages.text("schedule.weekly"));
        intervalMode.setText(messages.text("schedule.every"));
        cronMode.setText(messages.text("schedule.cron"));
        List.of(manualMode, dailyMode, weeklyMode, intervalMode, cronMode)
                .forEach(button -> button.setToggleGroup(modeGroup));

        daySelector.setItems(FXCollections.observableArrayList(DayOfWeek.values()));
        daySelector.setValue(DayOfWeek.SUNDAY);
        daySelector.setConverter(converter(
                day -> day.getDisplayName(TextStyle.FULL, messages.getLocale())));

        intervalUnit.setItems(FXCollections.observableArrayList(
                ChronoUnit.MINUTES, ChronoUnit.HOURS, ChronoUnit.DAYS));
        intervalUnit.setValue(ChronoUnit.HOURS);
        intervalUnit.setConverter(converter(unit -> messages.text("schedule.unit." + unit.name())));

        hourSpinner.setEditable(true);
        minuteSpinner.setEditable(true);
        intervalSpinner.setEditable(true);
        hourSpinner.setPrefWidth(80);
        minuteSpinner.setPrefWidth(80);
        intervalSpinner.setPrefWidth(90);

        cronField.setPromptText(messages.text("schedule.cronPrompt"));
        // Fields and digits read left to right; laid out the other way, "0 30 2" would show as "2 30 0".
        cronField.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);
        cronError.setStyle("-fx-text-fill: #cf222e;");
        cronError.setWrapText(true);

        // The time of day as it is written, hours then minutes, in either direction.
        HBox timeOfDay = new HBox(6, hourSpinner, new Label(":"), minuteSpinner);
        timeOfDay.setNodeOrientation(NodeOrientation.LEFT_TO_RIGHT);

        // Two columns, and no node spans them: the wrapping cronError gives the grid a horizontal
        // content bias, and the grid then laid out every node that spanned columns at its minimum
        // width, the cron field 14 pixels wide and the time of day cut to "...".
        GridPane grid = new GridPane();
        grid.setHgap(8);
        grid.setVgap(8);

        grid.add(manualMode, 0, 0);

        grid.add(dailyMode, 0, 1);
        grid.add(new HBox(6, new Label(messages.text("schedule.at")), timeOfDay), 1, 1);

        grid.add(weeklyMode, 0, 2);
        grid.add(new HBox(6, new Label(messages.text("schedule.on")), daySelector), 1, 2);

        grid.add(intervalMode, 0, 3);
        grid.add(new HBox(6, intervalSpinner, intervalUnit), 1, 3);

        grid.add(cronMode, 0, 4);
        grid.add(cronField, 1, 4);
        grid.add(cronError, 1, 5);

        preview.setPrefHeight(140);
        preview.setPlaceholder(new Label(messages.text("schedule.neverFires")));

        catchUp.setText(messages.text("schedule.catchUp"));
        catchUp.setWrapText(true);

        getChildren().addAll(
                new Label(messages.text("schedule.question")),
                grid,
                catchUp,
                new Label(messages.text("schedule.nextRuns")),
                preview);
    }

    private static <T> StringConverter<T> converter(Function<T, String> toText) {
        return new StringConverter<>() {
            @Override
            public String toString(T value) {
                return value == null ? "" : toText.apply(value);
            }

            @Override
            public T fromString(String text) {
                return null;
            }
        };
    }

    private void applyInitial(Schedule initial) {
        if (initial != null && initial.isCatchUpIfMissed()) {
            catchUp.setSelected(true);
            catchUpDelay = initial.getCatchUpDelay();
        }
        if (initial == null || initial.getKind() == Schedule.Kind.MANUAL) {
            manualMode.setSelected(true);
            return;
        }
        if (initial.getKind() == Schedule.Kind.FIXED_INTERVAL) {
            intervalMode.setSelected(true);
            Duration interval = initial.getInterval();
            if (interval.toDays() > 0 && interval.toHoursPart() == 0) {
                intervalUnit.setValue(ChronoUnit.DAYS);
                intervalSpinner.getValueFactory().setValue((int) interval.toDays());
            } else if (interval.toHours() > 0 && interval.toMinutesPart() == 0) {
                intervalUnit.setValue(ChronoUnit.HOURS);
                intervalSpinner.getValueFactory().setValue((int) interval.toHours());
            } else {
                intervalUnit.setValue(ChronoUnit.MINUTES);
                intervalSpinner.getValueFactory().setValue((int) Math.max(1, interval.toMinutes()));
            }
            return;
        }
        cronField.setText(initial.getCron());
        // Schedule.dailyAt and weeklyOn are stored as the cron they make; shown as made.
        String cron = initial.getCron().trim();
        Matcher daily = DAILY.matcher(cron);
        if (daily.matches() && showTime(daily)) {
            dailyMode.setSelected(true);
            return;
        }
        Matcher weekly = WEEKLY.matcher(cron);
        if (weekly.matches() && showTime(weekly)) {
            int day = Integer.parseInt(weekly.group(3));
            daySelector.setValue(day == 0 ? DayOfWeek.SUNDAY : DayOfWeek.of(day));
            weeklyMode.setSelected(true);
            return;
        }
        cronMode.setSelected(true);
    }

    /** Puts the minute and hour of a daily or weekly cron in the spinners, if they are a time. */
    private boolean showTime(Matcher cron) {
        int minute = Integer.parseInt(cron.group(1));
        int hour = Integer.parseInt(cron.group(2));
        if (minute > 59 || hour > 23) {
            return false;
        }
        hourSpinner.getValueFactory().setValue(hour);
        minuteSpinner.getValueFactory().setValue(minute);
        return true;
    }

    private void wireUpdates() {
        modeGroup.selectedToggleProperty().addListener((obs, old, selected) -> {
            updateEnabledState();
            rebuildSchedule();
        });
        hourSpinner.valueProperty().addListener((o, a, b) -> rebuildSchedule());
        minuteSpinner.valueProperty().addListener((o, a, b) -> rebuildSchedule());
        daySelector.valueProperty().addListener((o, a, b) -> rebuildSchedule());
        intervalSpinner.valueProperty().addListener((o, a, b) -> rebuildSchedule());
        intervalUnit.valueProperty().addListener((o, a, b) -> rebuildSchedule());
        cronField.textProperty().addListener((o, a, b) -> rebuildSchedule());
        catchUp.selectedProperty().addListener((o, a, b) -> rebuildSchedule());
        updateEnabledState();
    }

    private void updateEnabledState() {
        Toggle selected = modeGroup.getSelectedToggle();
        boolean daily = selected == dailyMode;
        boolean weekly = selected == weeklyMode;
        boolean interval = selected == intervalMode;
        boolean cron = selected == cronMode;

        hourSpinner.setDisable(!(daily || weekly));
        minuteSpinner.setDisable(!(daily || weekly));
        daySelector.setDisable(!weekly);
        intervalSpinner.setDisable(!interval);
        intervalUnit.setDisable(!interval);
        cronField.setDisable(!cron);
        // A manual schedule has no runs to miss.
        catchUp.setDisable(selected == null || selected == manualMode);
    }

    private void rebuildSchedule() {
        showProblem("");
        Toggle selected = modeGroup.getSelectedToggle();

        Schedule result;
        try {
            if (selected == dailyMode) {
                result = Schedule.dailyAt(hourSpinner.getValue(), minuteSpinner.getValue());
            } else if (selected == weeklyMode) {
                result = Schedule.weeklyOn(daySelector.getValue(),
                        hourSpinner.getValue(), minuteSpinner.getValue());
            } else if (selected == intervalMode) {
                result = Schedule.every(intervalDuration());
            } else if (selected == cronMode) {
                String expression = cronField.getText();
                if (!CronExpression.isValid(expression)) {
                    // Keep the previous valid schedule while the user is mid-typing.
                    showProblem(messages.text("schedule.cronInvalid"));
                    preview.getItems().clear();
                    return;
                }
                result = Schedule.cron(expression);
            } else {
                result = Schedule.manual();
            }
        } catch (RuntimeException e) {
            showProblem(e.getMessage() != null ? e.getMessage() : messages.text("schedule.cronInvalid"));
            preview.getItems().clear();
            return;
        }

        if (result.isAutomatic() && catchUp.isSelected()) {
            result = result.catchUpIfMissed(catchUpDelay);
        }
        schedule.set(result);
        updatePreview(result);
    }

    private void showProblem(String text) {
        cronError.setText(text);
        problem.set(text);
    }

    private Duration intervalDuration() {
        return Duration.of(intervalSpinner.getValue(), intervalUnit.getValue());
    }

    private void updatePreview(Schedule value) {
        if (!value.isAutomatic()) {
            preview.getItems().clear();
            return;
        }
        List<String> upcoming = BackupScheduler.preview(value, 5).stream()
                .map(messages::longDateTime)
                .toList();
        preview.getItems().setAll(upcoming);
    }

    /** The schedule currently described by the form. */
    public Schedule getSchedule() {
        return schedule.get();
    }

    public ObjectProperty<Schedule> scheduleProperty() {
        return schedule;
    }

    /**
     * Why the form describes no schedule, such as a cron expression not valid yet, in the pane's
     * language; empty when it describes one. Meanwhile {@link #getSchedule()} is still the last
     * schedule it did describe, so a caller that saves should wait for this to be empty.
     */
    public ReadOnlyStringProperty problemProperty() {
        return problem.getReadOnlyProperty();
    }

    public String getProblem() {
        return problem.get();
    }
}
