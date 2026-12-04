package io.github.mohamedsalah13.backupmanager.core.settings;

import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * The {@link DestinationType}s on the classpath: the built-in local folder first, then every one
 * a module registers with {@link ServiceLoader}.
 */
public final class DestinationTypes {

    private static final Logger log = LoggerFactory.getLogger(DestinationTypes.class);

    /** The library's own types and the modules that bring them, to name in an error. */
    private static final Map<String, String> MODULES = Map.of(
            "s3", "backup-manager-storage-s3",
            "gdrive", "backup-manager-storage-gdrive",
            "dropbox", "backup-manager-storage-dropbox");

    private DestinationTypes() {
    }

    /** Every type available, the local folder first. */
    public static List<DestinationType> available() {
        Map<String, DestinationType> found = new LinkedHashMap<>();
        found.put(LocalDestinationType.ID, new LocalDestinationType());
        // The application's class loader decides what is installed; in a container it need
        // not be this library's own, which is asked second.
        load(Thread.currentThread().getContextClassLoader(), found);
        load(DestinationTypes.class.getClassLoader(), found);
        return List.copyOf(found.values());
    }

    public static Optional<DestinationType> find(String id) {
        return available().stream().filter(type -> type.id().equals(id)).findFirst();
    }

    /**
     * The type named {@code id}.
     *
     * @throws BackupException.Configuration when it is not on the classpath, naming the module
     *         that brings it if it is one of the library's
     */
    public static DestinationType require(String id) {
        return find(id).orElseThrow(() -> new BackupException.Configuration(moduleOf(id)
                .map(module -> "The destination type '" + id + "' needs the optional module '" + module
                        + "'. Add io.github.mohamedsalah13:" + module + " to the application's dependencies.")
                .orElse("Unknown destination type '" + id + "'. Available: "
                        + available().stream().map(DestinationType::id).toList())));
    }

    /** The library module that brings the type {@code id}, when it is one of the library's own. */
    public static Optional<String> moduleOf(String id) {
        return Optional.ofNullable(MODULES.get(id));
    }

    private static void load(ClassLoader loader, Map<String, DestinationType> found) {
        if (loader == null) {
            return;
        }
        Iterator<DestinationType> types = ServiceLoader.load(DestinationType.class, loader).iterator();
        // ServiceLoader moves past a provider that fails "on a best effort basis"; this bounds a
        // failure it cannot get past.
        int failures = 0;
        while (failures < 16) {
            try {
                if (!types.hasNext()) {
                    return;
                }
                DestinationType type = types.next();
                found.putIfAbsent(type.id(), type);
            } catch (ServiceConfigurationError | LinkageError e) {
                // A module whose own dependencies are missing: offer the rest.
                failures++;
                log.warn("A destination type could not be loaded: {}", e.toString());
            }
        }
    }
}
