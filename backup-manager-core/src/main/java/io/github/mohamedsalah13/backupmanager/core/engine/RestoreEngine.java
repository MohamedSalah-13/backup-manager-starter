package io.github.mohamedsalah13.backupmanager.core.engine;

import io.github.mohamedsalah13.backupmanager.core.api.BackupCatalog;
import io.github.mohamedsalah13.backupmanager.core.api.Compressor;
import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.compress.Compressors;
import io.github.mohamedsalah13.backupmanager.core.crypto.NoEncryption;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import io.github.mohamedsalah13.backupmanager.core.util.Checksums;
import io.github.mohamedsalah13.backupmanager.core.util.FileNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reverses the backup pipeline: download, verify, decrypt, decompress, hand the payload
 * back to the source.
 *
 * <p>Restoring an incremental backup replays the whole chain — the anchoring full backup
 * first, then each increment in order — because an increment alone contains only what
 * changed. Each is applied on top of the ones before it, so the newest version of an item
 * wins; see {@link RestoreContext#nextLink}.
 */
public class RestoreEngine {

    private static final Logger log = LoggerFactory.getLogger(RestoreEngine.class);

    private final BackupCatalog catalog;
    private final ListenerDispatcher listeners;
    private final Path workRoot;
    private final Clock clock;

    public RestoreEngine(BackupCatalog catalog, ListenerDispatcher listeners, Path workRoot) {
        this(catalog, listeners, workRoot, Clock.systemUTC());
    }

    /** As {@link #RestoreEngine(BackupCatalog, ListenerDispatcher, Path)}, dating restore tests by {@code clock}. */
    public RestoreEngine(BackupCatalog catalog, ListenerDispatcher listeners, Path workRoot, Clock clock) {
        this.catalog = catalog;
        this.listeners = listeners != null ? listeners : new ListenerDispatcher();
        this.workRoot = workRoot;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * Restores {@code record} using the job's source, codecs and destinations.
     *
     * <p>The job supplies the decryption key and the destination to download from; the
     * record supplies which codec was used, so an artifact still restores after the job's
     * compression setting has been changed.
     */
    public void restore(BackupJob job, BackupRecord record, RestoreOptions options,
                        ProgressCallback progress, AtomicBoolean cancelFlag) {
        run(job, record, options, progress, cancelFlag, true);
    }

    /**
     * @param announce false for a restore test, which is not a restore: it fires none of the
     *                 {@code onRestore...} events, and its caller logs its outcome
     */
    private void run(BackupJob job, BackupRecord record, RestoreOptions options,
                     ProgressCallback progress, AtomicBoolean cancelFlag, boolean announce) {

        ProgressCallback callback = progress != null ? progress : ProgressCallback.NOOP;
        ProgressCallback combined = callback.andThen(listeners::onProgress);
        AtomicBoolean cancelled = cancelFlag != null ? cancelFlag : new AtomicBoolean(false);
        RestoreOptions opts = options != null ? options : new RestoreOptions();

        if (announce) {
            listeners.onRestoreStarted(record);
        }
        Path workDir = null;
        try {
            if (!record.getStatus().isRestorable()) {
                throw new BackupException(
                        "Backup " + record.getFileName() + " is not restorable (status "
                                + record.getStatus() + ")");
            }
            // A directory of its own, not one named after the record: a restore test may read
            // the same backup while it is being restored, and each deletes its directory after.
            workDir = Files.createTempDirectory(Files.createDirectories(workRoot), "restore-" + record.getId() + "-");

            List<BackupRecord> chain = resolveChain(record);
            if (chain.size() > 1) {
                log.info("Restoring a chain of {} backups, oldest first", chain.size());
            }

            RestoreContext ctx = null;
            for (int i = 0; i < chain.size(); i++) {
                BackupRecord link = chain.get(i);
                if (cancelled.get()) {
                    throw new InterruptedException("Restore cancelled");
                }
                combined.report(job.getName(), BackupPhase.PREPARING,
                        ProgressStep.RESTORING_LINK.with(i + 1, chain.size(), link.getFileName()));
                ctx = ctx == null
                        ? new RestoreContext(link, workDir, combined, cancelled)
                                .setChainLength(chain.size())
                                .setReplaceExisting(opts.isReplaceExisting())
                                .setContinueOnError(opts.isContinueOnError())
                                .setTargetOverride(opts.getTargetOverride())
                                .setDryRun(opts.isDryRun())
                        // Applied on top of the earlier links: it may not drop what they wrote,
                        // but what it holds is newer, so it replaces their copy of an item.
                        // The contexts share what was written, so this holds for any source.
                        : ctx.nextLink(link);
                restoreSingle(job, ctx, opts, workDir, combined);
            }

            if (announce) {
                combined.report(job.getName(), BackupPhase.DONE, ProgressStep.RESTORE_COMPLETE.with());
                listeners.onRestoreCompleted(record);
                log.info("Restored {} for job '{}'", record.getFileName(), job.getName());
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (announce) {
                listeners.onRestoreFailed(record, e);
            }
            throw new BackupException("Restore cancelled", e);
        } catch (Exception e) {
            if (announce) {
                log.error("Restore of {} failed: {}", record.getFileName(), e.toString(), e);
            }
            combined.report(job.getName(), BackupPhase.FAILED,
                    ProgressStep.FAILURE.with(BackupEngine.rootMessage(e)));
            if (announce) {
                listeners.onRestoreFailed(record, e);
            }
            throw e instanceof BackupException be
                    ? be
                    : new BackupException("Restore failed: " + BackupEngine.rootMessage(e), e);
        } finally {
            FileNames.deleteQuietly(workDir);
        }
    }

    private void restoreSingle(BackupJob job, RestoreContext ctx, RestoreOptions options,
                               Path workDir, ProgressCallback progress) throws Exception {

        BackupRecord record = ctx.getRecord();
        Path local = downloadArtifact(job, record, workDir, progress);

        if (options.isVerifyChecksum() && record.getChecksum() != null) {
            progress.report(job.getName(), BackupPhase.VERIFYING,
                    ProgressStep.VERIFYING_FILE.with(record.getFileName()));
            String actual = Checksums.ofFile(local, record.getChecksumAlgorithm());
            if (!Checksums.matches(record.getChecksum(), actual)) {
                throw new BackupException.Verification(
                        "Checksum mismatch for " + record.getFileName()
                                + ". The artifact is corrupt and restoring it would damage the target."
                                + " Expected " + record.getChecksum() + " but read " + actual + ".");
            }
        }

        Encryptor encryptor = record.isEncrypted() ? job.getEncryptor() : NoEncryption.INSTANCE;
        if (record.isEncrypted() && !encryptor.canDecrypt()) {
            throw new BackupException.Crypto(
                    "Backup " + record.getFileName() + " is encrypted but the job has no encryption"
                            + " configured. Set the same password that produced it.", null);
        }
        // The codec comes from the record, not the job: a job whose compression setting
        // changed must still be able to read what it wrote last month.
        Compressor compressor = Compressors.byId(record.getCompressorId());

        BackupSource source = job.getSource();
        try (InputStream fileIn = new BufferedInputStream(Files.newInputStream(local), 1 << 16);
             InputStream decrypted = encryptor.decrypt(fileIn);
             InputStream decompressed = compressor.decompress(decrypted)) {
            source.restore(ctx, decompressed);
        }
    }

    private Path downloadArtifact(BackupJob job, BackupRecord record, Path workDir,
                                  ProgressCallback progress) throws Exception {
        Path local = workDir.resolve(record.getFileName());
        List<String> failures = new ArrayList<>();

        for (StoredLocation location : record.availableLocations()) {
            StorageProvider provider = job.getDestinations().stream()
                    .filter(p -> p.name().equals(location.getProviderName()))
                    .findFirst().orElse(null);
            if (provider == null) {
                failures.add(location.getProviderName() + ": destination is not configured");
                continue;
            }
            try {
                progress.report(job.getName(), BackupPhase.PREPARING,
                        ProgressStep.FETCHING.with(record.getFileName(), provider.name()));
                provider.fetch(location.getPath(), local, progress);
                return local;
            } catch (Exception e) {
                // Fall through to the next copy: that is the entire point of having several.
                log.warn("Could not fetch {} from {}: {}",
                        record.getFileName(), provider.name(), e.toString());
                failures.add(provider.name() + ": " + BackupEngine.rootMessage(e));
            }
        }
        throw new BackupException("No copy of " + record.getFileName()
                + " could be retrieved. Tried: " + String.join("; ", failures));
    }

    /**
     * Walks back to the anchoring full backup and returns the chain oldest first.
     *
     * @throws BackupException when a link is missing, since a partial replay would leave
     *         the target silently inconsistent
     */
    public List<BackupRecord> resolveChain(BackupRecord record) {
        Deque<BackupRecord> chain = new ArrayDeque<>();
        BackupRecord current = record;
        int guard = 0;

        while (current != null) {
            chain.addFirst(current);
            if (!current.getType().requiresChain()) {
                return new ArrayList<>(chain);
            }
            String baseId = current.getBaseRecordId();
            if (baseId == null) {
                throw new BackupException(
                        "Backup " + current.getFileName() + " is " + current.getType()
                                + " but records no base backup; the chain is broken.");
            }
            if (catalog == null) {
                throw new BackupException("A catalog is required to restore an incremental backup");
            }
            BackupRecord base = catalog.findById(baseId).orElseThrow(() -> new BackupException(
                    "The chain for " + record.getFileName() + " is broken: base backup "
                            + baseId + " is no longer in the catalog."));
            if (++guard > 1000) {
                throw new BackupException("Backup chain for " + record.getFileName()
                        + " is longer than 1000 links or contains a cycle");
            }
            current = base;
        }
        return new ArrayList<>(chain);
    }

    /** Reads and decodes an artifact end to end without writing anything, to prove it is intact. */
    public boolean testRestore(BackupJob job, BackupRecord record, ProgressCallback progress) {
        return test(job, record, RestoreTest.Method.READ, progress).passed();
    }

    /**
     * Tests whether a backup restores, and says how it went instead of throwing.
     *
     * <p>{@link RestoreTest.Method#READ} reads the whole chain through as a dry run.
     * {@link RestoreTest.Method#SCRATCH} restores it for real into the source's
     * {@linkplain BackupSource#scratchTarget scratch target} and removes that again, whatever
     * the outcome; a source without one is read through instead, and the result says
     * {@code READ}. Either way the checksums are checked and no data the source backs up is
     * touched. This records nothing and fires no event; {@code BackupManager} does both.
     */
    public RestoreTest test(BackupJob job, BackupRecord record, RestoreTest.Method method,
                            ProgressCallback progress) {
        ProgressCallback callback = progress != null ? progress : ProgressCallback.NOOP;
        Instant testedAt = clock.instant();
        long start = System.nanoTime();
        BackupSource source = job.getSource();
        RestoreTest.Method used = RestoreTest.Method.READ;
        Path testDir = null;
        String scratch = null;
        try {
            RestoreOptions options = new RestoreOptions().setVerifyChecksum(true).setDryRun(true);
            if (method == RestoreTest.Method.SCRATCH) {
                testDir = Files.createTempDirectory(Files.createDirectories(workRoot), "restore-test-");
                scratch = source.scratchTarget(testDir).filter(target -> !target.isBlank()).orElse(null);
                if (scratch != null) {
                    used = RestoreTest.Method.SCRATCH;
                    options.setDryRun(false).setReplaceExisting(true).setTargetOverride(scratch);
                    callback.report(job.getName(), BackupPhase.PREPARING,
                            ProgressStep.RESTORING_TO_SCRATCH.with(scratch));
                } else {
                    log.info("The source of job '{}' has no scratch target, so its restore test reads "
                            + "the backup through instead", job.getName());
                }
            }
            run(job, record, options, callback, new AtomicBoolean(false), false);
            callback.report(job.getName(), BackupPhase.DONE, ProgressStep.RESTORE_TEST_PASSED.with());
            log.info("The restore test of {} for job '{}' passed ({})", record.getFileName(), job.getName(), used);
            return RestoreTest.passed(testedAt, used, since(start));
        } catch (RuntimeException | IOException e) {
            log.warn("The restore test of {} for job '{}' failed ({}): {}",
                    record.getFileName(), job.getName(), used, e.toString());
            return RestoreTest.failed(testedAt, used, since(start), BackupEngine.rootMessage(e));
        } finally {
            if (scratch != null) {
                try {
                    source.dropScratchTarget(scratch);
                } catch (Exception e) {
                    log.error("Could not remove {}, which the restore test of job '{}' restored into; "
                            + "remove it by hand: {}", scratch, job.getName(), e.toString());
                }
            }
            FileNames.deleteQuietly(testDir);
        }
    }

    private static Duration since(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos);
    }

    /** Knobs for a restore run. */
    public static final class RestoreOptions {

        private boolean replaceExisting = true;
        private boolean continueOnError;
        private boolean verifyChecksum = true;
        private boolean dryRun;
        private String targetOverride;

        public boolean isReplaceExisting() {
            return replaceExisting;
        }

        /**
         * False merges into existing data instead of overwriting it: what was at the target
         * before the restore is kept. Either way, a later backup of an incremental or
         * differential chain replaces what an earlier one restored, so the newest version wins.
         */
        public RestoreOptions setReplaceExisting(boolean replaceExisting) {
            this.replaceExisting = replaceExisting;
            return this;
        }

        public boolean isContinueOnError() {
            return continueOnError;
        }

        public RestoreOptions setContinueOnError(boolean continueOnError) {
            this.continueOnError = continueOnError;
            return this;
        }

        public boolean isVerifyChecksum() {
            return verifyChecksum;
        }

        /** Leave on unless the artifact is so large that hashing it twice is prohibitive. */
        public RestoreOptions setVerifyChecksum(boolean verifyChecksum) {
            this.verifyChecksum = verifyChecksum;
            return this;
        }

        public boolean isDryRun() {
            return dryRun;
        }

        public RestoreOptions setDryRun(boolean dryRun) {
            this.dryRun = dryRun;
            return this;
        }

        public String getTargetOverride() {
            return targetOverride;
        }

        /** Restores into a different database or folder than the one backed up. */
        public RestoreOptions setTargetOverride(String targetOverride) {
            this.targetOverride = targetOverride;
            return this;
        }
    }
}
