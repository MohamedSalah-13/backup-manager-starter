package io.github.mohamedsalah13.backupmanager.core.settings;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A kind of destination that settings can name, such as a local folder or an S3 bucket: the
 * fields it needs and how to make a {@link StorageProvider} from them.
 *
 * <p>The local folder is built in. Each storage module registers its own type with
 * {@link java.util.ServiceLoader}, in
 * {@code META-INF/services/io.github.mohamedsalah13.backupmanager.core.settings.DestinationType},
 * so a destination is offered only when its module is on the classpath, and settings never name
 * a class from a module that may be missing. {@link DestinationTypes} finds them.
 *
 * <p>A third-party destination plugs in the same way.
 */
public interface DestinationType {

    /** Stable name written into settings files, such as {@code "s3"}. Never change it. */
    String id();

    /** The English name shown for it; a UI may word it in its own language from {@link #id()}. */
    String displayName();

    /** The fields it needs, in the order a form shows them. */
    List<Field> fields();

    /**
     * Makes the destination. {@code values} holds each field's value by its key, secrets
     * included, and {@code "true"} or {@code "false"} for a {@link Kind#FLAG}. A field left empty
     * is absent.
     *
     * @throws io.github.mohamedsalah13.backupmanager.core.model.BackupException.Configuration
     *         when the values cannot make one
     */
    StorageProvider create(String name, Map<String, String> values);

    /** A few words on where it stores, for a list of destinations: by default its first field. */
    default String summary(Map<String, String> values) {
        List<Field> fields = fields();
        if (fields.isEmpty()) {
            return "";
        }
        String first = values.get(fields.get(0).key());
        return first != null ? first : "";
    }

    /** What a field holds, and so how a form asks for it. */
    enum Kind {
        TEXT,
        /** Kept in the {@link SecretStore}, never in the settings file; asked for without echo. */
        SECRET,
        /** A folder on this machine or the network. */
        FOLDER,
        /** A file on this machine, such as a key file. */
        FILE,
        /** On or off. */
        FLAG
    }

    /**
     * One field of a destination.
     *
     * @param key      its name in the settings file and in {@link #create}'s values
     * @param kind     what it holds
     * @param required whether a destination of this type needs it
     * @param label    its English label
     * @param hint     an English line on what to enter, or {@code null}
     */
    record Field(String key, Kind kind, boolean required, String label, String hint) {

        public Field {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(label, "label");
        }

        public boolean isSecret() {
            return kind == Kind.SECRET;
        }
    }
}
