package io.github.mohamedsalah13.backupmanager.core.catalog;

import io.github.mohamedsalah13.backupmanager.core.api.BackupCatalog;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider.RemoteEntry;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import io.github.mohamedsalah13.backupmanager.core.util.FileNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Rebuilds catalog entries from the manifests stored beside a job's artifacts.
 *
 * <p>This is the path back after the machine that held the catalog is gone: configure the
 * same job against the surviving destination, rebuild, and restore as usual.
 *
 * <p>A record's location is always rewritten to where its copy was actually found. The path
 * a manifest recorded can be stale — a local destination stores absolute paths, and the
 * backup disk rarely comes back under the same drive letter — so only a copy that was seen
 * during the rebuild is trusted.
 */
public final class CatalogRebuilder {

    private static final Logger log = LoggerFactory.getLogger(CatalogRebuilder.class);

    private final BackupCatalog catalog;
    private final Path workRoot;

    public CatalogRebuilder(BackupCatalog catalog, Path workRoot) {
        this.catalog = catalog;
        this.workRoot = workRoot;
    }

    /** Reads every destination of the job. One unreachable destination does not stop the others. */
    public Result rebuild(BackupJob job) {
        Result total = Result.EMPTY;
        for (StorageProvider provider : job.getDestinations()) {
            total = total.plus(rebuild(job, provider));
        }
        return total;
    }

    /** Reads one destination, which does not have to be one the job is configured with. */
    public Result rebuild(BackupJob job, StorageProvider provider) {
        List<RemoteEntry> entries;
        try {
            provider.init();
            entries = provider.list(job.getPathPrefix());
        } catch (Exception e) {
            log.warn("Could not list '{}' for job '{}': {}", provider.name(), job.getName(), e.toString());
            return Result.problem(provider.name() + ": could not list the destination: " + e.getMessage());
        }

        Path workDir = null;
        Counts counts = new Counts();
        try {
            workDir = Files.createDirectories(workRoot.resolve("import-" + UUID.randomUUID()));
            for (RemoteEntry entry : entries) {
                if (entry.directory() || !BackupManifest.isManifest(entry.fileName())) {
                    continue;
                }
                importOne(job, provider, entry, workDir, counts);
            }
        } catch (IOException e) {
            throw new BackupException("Could not create a work directory under " + workRoot, e);
        } finally {
            FileNames.deleteQuietly(workDir);
        }

        Result result = counts.toResult();
        log.info("Catalog rebuild for job '{}' from '{}': {}", job.getName(), provider.name(), result);
        return result;
    }

    private void importOne(BackupJob job, StorageProvider provider, RemoteEntry entry,
                           Path workDir, Counts counts) {
        String manifestPath = entry.path();
        try {
            Path local = workDir.resolve(UUID.randomUUID() + ".json");
            provider.fetch(manifestPath, local, ProgressCallback.NOOP);
            BackupRecord found = BackupManifest.read(local);

            if (!job.getName().equals(found.getJobName())) {
                // Another job writing into the same folder; not ours to adopt.
                counts.skipped++;
                return;
            }
            String artifactPath = BackupManifest.artifactPathOf(manifestPath);
            if (!provider.exists(artifactPath)) {
                counts.skipped++;
                counts.problems.add(provider.name() + ": " + manifestPath + " has no artifact beside it");
                return;
            }

            Optional<BackupRecord> existing = catalog.findById(found.getId());
            if (existing.isPresent() && hasUsableCopyOn(existing.get(), provider)) {
                counts.unchanged++;
                return;
            }

            BackupRecord target = existing.orElse(found);
            if (existing.isEmpty()) {
                // Locations a manifest lists for other destinations are unverified; each
                // destination adds its own when it is read.
                target.getLocations().clear();
            }
            target.getLocations().removeIf(l -> provider.name().equals(l.getProviderName()));
            target.addLocation(StoredLocation.success(provider.name(), artifactPath, found.getStoredSize()));
            catalog.save(target);

            if (existing.isPresent()) {
                counts.updated++;
            } else {
                counts.imported++;
            }
        } catch (Exception e) {
            log.warn("Could not import {} from '{}': {}", manifestPath, provider.name(), e.toString());
            counts.problems.add(provider.name() + ": " + manifestPath + ": " + e.getMessage());
        }
    }

    private static boolean hasUsableCopyOn(BackupRecord record, StorageProvider provider) {
        return record.getLocations().stream()
                .anyMatch(l -> l.isAvailable() && provider.name().equals(l.getProviderName()));
    }

    private static final class Counts {
        int imported;
        int updated;
        int unchanged;
        int skipped;
        final List<String> problems = new ArrayList<>();

        Result toResult() {
            return new Result(imported, updated, unchanged, skipped, List.copyOf(problems));
        }
    }

    /**
     * Outcome of a rebuild.
     *
     * @param imported  records that were not in the catalog and now are
     * @param updated   records already in the catalog that gained a copy on this destination
     * @param unchanged records the catalog already knew, copy included
     * @param skipped   manifests that belong to another job or have no artifact beside them
     * @param problems  one line per manifest or destination that could not be read
     */
    public record Result(int imported, int updated, int unchanged, int skipped, List<String> problems) {

        public static final Result EMPTY = new Result(0, 0, 0, 0, List.of());

        static Result problem(String message) {
            return new Result(0, 0, 0, 0, List.of(message));
        }

        public Result plus(Result other) {
            List<String> merged = new ArrayList<>(problems);
            merged.addAll(other.problems);
            return new Result(imported + other.imported, updated + other.updated,
                    unchanged + other.unchanged, skipped + other.skipped, List.copyOf(merged));
        }

        public boolean hasProblems() {
            return !problems.isEmpty();
        }
    }
}
