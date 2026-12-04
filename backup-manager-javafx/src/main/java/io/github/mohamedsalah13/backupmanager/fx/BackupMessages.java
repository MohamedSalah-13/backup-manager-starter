package io.github.mohamedsalah13.backupmanager.fx;

import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupProgress;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import javafx.geometry.NodeOrientation;
import javafx.scene.Node;
import javafx.scene.control.Dialog;

import java.text.MessageFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DecimalStyle;
import java.time.format.FormatStyle;
import java.time.temporal.TemporalAccessor;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.Set;

/**
 * The words and formats the JavaFX panes use, in one language.
 *
 * <p>The library ships English and Arabic ({@code messages.properties} and
 * {@code messages_ar.properties} in this package). A language it does not ship falls back to
 * English, whatever the machine's own language is. For a right-to-left language the panes and
 * their dialogs are laid out right to left.
 *
 * <pre>{@code
 * BackupMessages arabic = BackupMessages.forLocale(Locale.forLanguageTag("ar"));
 * FxBackupService service = new FxBackupService(manager, arabic);
 * tab.setContent(new BackupHistoryPane(service));   // in Arabic, right to left
 * }</pre>
 *
 * <p>An application can reword any text, or add a language, with a bundle of its own:
 * {@link #forLocale(Locale, ResourceBundle)} looks each key up there first and falls back to the
 * library's. Its values are {@link MessageFormat} patterns, so a single quote is written twice.
 *
 * <p>Dates and sizes are formatted for the locale too, including its digits: Arabic uses
 * Arabic-Indic digits unless the locale asks for others, as {@code ar-u-nu-latn} does.
 *
 * <p>An error message from the engine, a database or a cloud service is shown as it came.
 */
public final class BackupMessages {

    /** Base name of the library's own bundle. */
    public static final String BUNDLE = "io.github.mohamedsalah13.backupmanager.fx.messages";

    private static final Set<String> RIGHT_TO_LEFT_LANGUAGES =
            Set.of("ar", "fa", "he", "iw", "ur", "ps", "sd", "ug", "yi", "ji", "dv", "ckb");

    private static final String[] SIZE_UNITS = {"KB", "MB", "GB", "TB", "PB"};

    /** U+200E LEFT-TO-RIGHT MARK: a strong left-to-right character that is not drawn. */
    private static final char LEFT_TO_RIGHT_MARK = 0x200E;

    private final Locale locale;
    private final ResourceBundle library;
    private final ResourceBundle overrides;
    private final DateTimeFormatter dateTime;
    private final DateTimeFormatter dateTimeToMinute;
    private final DateTimeFormatter longDateTime;

    private BackupMessages(Locale locale, ResourceBundle overrides) {
        this.locale = Objects.requireNonNull(locale, "locale");
        this.library = libraryBundle(locale);
        this.overrides = overrides;
        DecimalStyle digits = DecimalStyle.of(locale);
        this.dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
                .withLocale(locale).withDecimalStyle(digits).withZone(ZoneId.systemDefault());
        this.dateTimeToMinute = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale).withDecimalStyle(digits).withZone(ZoneId.systemDefault());
        this.longDateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.MEDIUM)
                .withLocale(locale).withDecimalStyle(digits);
    }

    /** The language of the machine, {@link Locale#getDefault()}. */
    public static BackupMessages forDefaultLocale() {
        return forLocale(Locale.getDefault());
    }

    public static BackupMessages forLocale(Locale locale) {
        return new BackupMessages(locale, null);
    }

    /**
     * As {@link #forLocale(Locale)}, taking each text from {@code overrides} where it has the key.
     * Use it to reword some texts, or to add a language the library does not ship.
     */
    public static BackupMessages forLocale(Locale locale, ResourceBundle overrides) {
        return new BackupMessages(locale, Objects.requireNonNull(overrides, "overrides"));
    }

    /**
     * The library's bundle for the locale, or its English one. {@code getBundle} falls back to
     * the machine's language before the base bundle, which on an Arabic machine would answer a
     * request for French, or English, in Arabic.
     */
    private static ResourceBundle libraryBundle(Locale locale) {
        ResourceBundle found = ResourceBundle.getBundle(BUNDLE, locale);
        String language = found.getLocale().getLanguage();
        if (!language.isEmpty() && !language.equals(locale.getLanguage())) {
            return ResourceBundle.getBundle(BUNDLE, Locale.ROOT);
        }
        return found;
    }

    public Locale getLocale() {
        return locale;
    }

    /** True for a language written right to left, such as Arabic. */
    public boolean isRightToLeft() {
        return RIGHT_TO_LEFT_LANGUAGES.contains(locale.getLanguage());
    }

    /**
     * {@link NodeOrientation#RIGHT_TO_LEFT} for a right-to-left language. Otherwise
     * {@link NodeOrientation#INHERIT}, so a pane follows the window it is placed in.
     */
    public NodeOrientation getOrientation() {
        return isRightToLeft() ? NodeOrientation.RIGHT_TO_LEFT : NodeOrientation.INHERIT;
    }

    /**
     * The text for {@code key}, with {@code args} put in. A key found nowhere is returned as it
     * is, so a missing text shows up on screen rather than failing the pane.
     */
    public String text(String key, Object... args) {
        String pattern = pattern(key);
        return pattern == null ? key : format(pattern, args);
    }

    /**
     * The text for {@code key}, or {@code fallback} as it is when no bundle has the key: the
     * English a destination type from outside the library brings with it.
     */
    String textOr(String key, String fallback, Object... args) {
        String pattern = pattern(key);
        return pattern == null ? fallback : format(pattern, args);
    }

    /**
     * {@code value} as it is written, left to right, for a text of this language to hold: a path,
     * a bucket, an address. Inside a right-to-left text the bidirectional algorithm gives a
     * neutral character at either end of a value the direction of the text around it, so the
     * {@code \\} that starts a network path is drawn after it, and {@code \\nas\backups} reads
     * {@code nas\backups\\}. A left-to-right mark on each side holds those characters to the
     * value. In a left-to-right language the value is returned as it is.
     *
     * <p>A mark rather than an isolate (U+2066 to U+2069) or an embedding (U+202A to U+202C):
     * JavaFX 21 puts all of them in the right order, but in common fonts, such as Tahoma, Arial
     * and Times New Roman, it draws the isolates and the embeddings as boxes or bars, and the mark
     * in none of them. A mark does not reorder a value that holds right-to-left text itself, such
     * as a folder with an Arabic name; the text field holding the path shows it as it is.
     */
    String leftToRight(String value) {
        if (value == null || value.isEmpty() || !isRightToLeft()) {
            return value;
        }
        return LEFT_TO_RIGHT_MARK + value + LEFT_TO_RIGHT_MARK;
    }

    public String phase(BackupPhase phase) {
        return text("phase." + phase.name());
    }

    public String status(BackupStatus status) {
        return text("status." + status.name());
    }

    public String type(BackupType type) {
        return text("type." + type.name());
    }

    /** A progress update as one line for a status bar: the phase, then what it is doing. */
    public String progress(BackupProgress progress) {
        String phase = phase(progress.phase());
        String detail = progress.message() != null ? message(progress.message()) : progress.detail();
        return detail == null || detail.isBlank() ? phase : text("service.progress", phase, detail);
    }

    /** A progress step in this language, with each size formatted for the locale. */
    public String message(ProgressMessage message) {
        String pattern = pattern("progress." + message.step().name());
        if (pattern == null) {
            pattern = message.step().getEnglishPattern();
        }
        Object[] args = message.args().stream()
                .map(arg -> arg instanceof ProgressMessage.Size size ? size(size.bytes()) : arg)
                .toArray();
        return format(pattern, args);
    }

    /** A number of bytes, such as {@code 1.2 MB}, in this language's units and digits. */
    public String size(long bytes) {
        if (bytes < 0) {
            return text("size.unknown");
        }
        if (bytes < 1024) {
            return text("size.B", bytes);
        }
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < SIZE_UNITS.length - 1) {
            value /= 1024;
            unit++;
        }
        return text("size." + SIZE_UNITS[unit], value);
    }

    /** A length of time in whole seconds. */
    public String seconds(Duration duration) {
        return text("duration.seconds", duration.toSeconds());
    }

    /** A moment in this machine's time zone, to the second. */
    public String dateTime(Instant instant) {
        return dateTime.format(instant);
    }

    /** A moment in this machine's time zone, to the minute. */
    public String dateTimeToMinute(TemporalAccessor moment) {
        return dateTimeToMinute.format(moment);
    }

    /** A date and time in its own time zone, with the day of the week. */
    public String longDateTime(TemporalAccessor moment) {
        return longDateTime.format(moment);
    }

    /** Lays out a pane in this language's direction. */
    void orient(Node node) {
        node.setNodeOrientation(getOrientation());
    }

    /** Lays out a dialog in this language's direction; it is a window of its own. */
    void orient(Dialog<?> dialog) {
        dialog.getDialogPane().setNodeOrientation(getOrientation());
    }

    private String pattern(String key) {
        if (overrides != null && overrides.containsKey(key)) {
            return overrides.getString(key);
        }
        try {
            return library.getString(key);
        } catch (MissingResourceException e) {
            return null;
        }
    }

    private String format(String pattern, Object[] args) {
        return new MessageFormat(pattern, locale).format(args == null ? new Object[0] : args);
    }

    @Override
    public String toString() {
        return "BackupMessages[" + locale.toLanguageTag() + "]";
    }
}
