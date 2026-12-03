package io.github.mohamedsalah13.backupmanager.core.model;

import io.github.mohamedsalah13.backupmanager.core.util.FileNames;

import java.text.MessageFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * What a progress update says, as a {@link ProgressStep} and its arguments rather than finished
 * text, so a user interface can word it in its own language. {@link #toEnglish()} is the text the
 * library puts in {@link BackupProgress#detail()}.
 *
 * <p>The arguments are strings, numbers, or a {@link Size} for a number of bytes.
 */
public record ProgressMessage(ProgressStep step, List<Object> args) {

    public ProgressMessage {
        if (step == null) {
            throw new IllegalArgumentException("A progress message needs a step");
        }
        // Not List.copyOf: an argument may be null, and is then shown as "null".
        args = args == null ? List.of() : Collections.unmodifiableList(Arrays.asList(args.toArray()));
    }

    ProgressMessage(ProgressStep step, Object[] args) {
        this(step, args == null ? null : Arrays.asList(args));
    }

    /** A number of bytes, which a user interface formats for its reader. */
    public static Size size(long bytes) {
        return new Size(bytes);
    }

    /** The message in English, as the library has always worded it. */
    public String toEnglish() {
        // Each argument as plain text, so a number keeps the digits it had: "12345", not "12,345".
        Object[] plain = args.stream().map(String::valueOf).toArray();
        return new MessageFormat(step.getEnglishPattern(), Locale.ENGLISH).format(plain);
    }

    @Override
    public String toString() {
        return toEnglish();
    }

    /**
     * A number of bytes in a message. Its {@link #toString()} is the English form, such as
     * {@code 1.2 MB}.
     */
    public record Size(long bytes) {

        @Override
        public String toString() {
            return FileNames.humanSize(bytes);
        }
    }
}
