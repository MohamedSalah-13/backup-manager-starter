package io.github.mohamedsalah13.backupmanager.notify;

import java.text.MessageFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DecimalStyle;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Objects;
import java.util.ResourceBundle;

/**
 * The words of the notifications, in one language, and the time zone their dates are shown in.
 *
 * <p>The library ships English and Arabic ({@code messages.properties} and
 * {@code messages_ar.properties} in this package). A language it does not ship gets English,
 * whatever the machine's own language is. An application can reword any text, or add a
 * language, with a bundle of its own: {@link #forLocale(Locale, ResourceBundle)} looks each
 * key up there first. The values are {@link MessageFormat} patterns, so a single quote is
 * written twice.
 *
 * <p>An error message from the engine, a database or a cloud service is shown as it came.
 */
public final class NotificationTexts {

    /** Base name of the library's own bundle. */
    public static final String BUNDLE = "io.github.mohamedsalah13.backupmanager.notify.messages";

    private final Locale locale;
    private final ResourceBundle library;
    private final ResourceBundle overrides;
    private final ZoneId zone;
    private final DateTimeFormatter dateTime;

    private NotificationTexts(Locale locale, ResourceBundle overrides, ZoneId zone) {
        this.locale = Objects.requireNonNull(locale, "locale");
        this.library = libraryBundle(locale);
        this.overrides = overrides;
        this.zone = Objects.requireNonNull(zone, "zone");
        this.dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale).withDecimalStyle(DecimalStyle.of(locale)).withZone(zone);
    }

    /** The language of the machine, {@link Locale#getDefault()}, and its time zone. */
    public static NotificationTexts forDefaultLocale() {
        return forLocale(Locale.getDefault());
    }

    /** The texts in this language, with dates in the machine's time zone. */
    public static NotificationTexts forLocale(Locale locale) {
        return new NotificationTexts(locale, null, ZoneId.systemDefault());
    }

    /** As {@link #forLocale(Locale)}, taking each text from {@code overrides} where it has the key. */
    public static NotificationTexts forLocale(Locale locale, ResourceBundle overrides) {
        return new NotificationTexts(locale, Objects.requireNonNull(overrides, "overrides"), ZoneId.systemDefault());
    }

    /** The same texts, with dates shown in another time zone, such as the one the shop is in. */
    public NotificationTexts withZone(ZoneId zone) {
        return new NotificationTexts(locale, overrides, zone);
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

    public ZoneId getZone() {
        return zone;
    }

    /**
     * The text for {@code key}, with {@code args} put in. A key found nowhere is returned as it
     * is, so a missing text shows up in the message rather than losing the message.
     */
    public String text(String key, Object... args) {
        String pattern = pattern(key);
        return pattern == null ? key : new MessageFormat(pattern, locale).format(args == null ? new Object[0] : args);
    }

    /** A moment in this time zone, to the minute. */
    public String dateTime(Instant instant) {
        return dateTime.format(instant);
    }

    /** A length of time in its largest whole unit: days from two days on, hours from one hour on. */
    public String duration(Duration duration) {
        if (duration.compareTo(Duration.ofDays(2)) >= 0) {
            return text("duration.days", duration.toDays());
        }
        if (duration.compareTo(Duration.ofHours(1)) >= 0) {
            return text("duration.hours", duration.toHours());
        }
        return text("duration.minutes", Math.max(0, duration.toMinutes()));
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

    @Override
    public String toString() {
        return "NotificationTexts[" + locale.toLanguageTag() + ", " + zone + "]";
    }
}
