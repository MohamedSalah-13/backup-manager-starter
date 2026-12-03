package io.github.mohamedsalah13.backupmanager.core.engine;

import io.github.mohamedsalah13.backupmanager.core.api.BackupCatalog;
import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.catalog.BackupManifest;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import io.github.mohamedsalah13.backupmanager.core.retention.ChainGuard;
import io.github.mohamedsalah13.backupmanager.core.util.Checksums;
import io.github.mohamedsalah13.backupmanager.core.util.CountingOutputStream;
import io.github.mohamedsalah13.backupmanager.core.util.FileNames;
import io.github.mohamedsalah13.backupmanager.core.util.NonClosingOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the backup pipeline: dump the source, compress, encrypt, checksum, copy to every
 * destination, record the result and apply retention.
 *
 * <p>The artifact is staged to a local temporary file before it is uploaded. Streaming
 * straight to each destination would be leaner, but staging buys three things that matter
 * more: the checksum is known before anything is published, a second destination costs
 * one more copy rather than one more dump, and a failed upload is retried from the staged
 * file without touching the source database again.
 */
public class BackupEngine {

    private static final Logger log = LoggerFactory.getLogger(BackupEngine.class);

    /** Record attribute: how many tries the dump took, present only when it took more than one. */
    public static final String ATTR_DUMP_ATTEMPTS = "dumpAttempts";

    private final BackupCatalog catalog;
    private final ListenerDispatcher listeners;
    private final Path workRoot;
    private final Clock clock;
    private final ZoneId zone;

    public BackupEngine(BackupCatalog catalog, ListenerDispatcher listeners, Path workRoot) {
        this(catalog, listeners, workRoot, Clock.systemDefaultZone());
    }

    public BackupEngine(BackupCatalog catalog, ListenerDispatcher listeners, Path workRoot, Clock clock) {
        this.catalog = catalog;
        this.listeners = listeners != null ? listeners : new ListenerDispatcher();
        this.workRoot = workRoot;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.zone = this.clock.getZone();
    }

    /**
     * Executes a job and records the outcome: one run, one record.
     *
     * <p>A step that fails is tried again on its own, up to {@link BackupJob#getMaxRetries()}
     * times with {@link BackupJob#getRetryDelay()} between tries. A failed dump is taken again
     * from the start. A destination that refuses the artifact is offered the same staged file
     * again, and only that destination: the database is not read three times because a NAS is
     * switched off. {@link BackupJob#getTimeout()} bounds the whole run, waits included.
     *
     * @return the record, saved in the catalog whatever the outcome — a failed run is
     *         evidence and belongs in the history too
     */
    public BackupRecord run(BackupJob job, BackupType type,
                            ProgressCallback progress, AtomicBoolean cancelFlag) {
        return run(job, type, progress, cancelFlag, null);
    }

    /**
     * As {@link #run(BackupJob, BackupType, ProgressCallback, AtomicBoolean)}, with a time limit
     * of this run's own, such as the time an application gives a backup as it closes. When it
     * is shorter than the job's timeout it applies instead, and a run still going at it is
     * stopped and fails as one that overruns the timeout does.
     *
     * @param runLimit null or zero for the job's timeout alone
     */
    public BackupRecord run(BackupJob job, BackupType type, ProgressCallback progress,
                            AtomicBoolean cancelFlag, Duration runLimit) {

        BackupType requested = type != null ? type : job.getDefaultType();
        AtomicBoolean cancelled = cancelFlag != null ? cancelFlag : new AtomicBoolean(false);
        ProgressCallback callback = progress != null ? progress : ProgressCallback.NOOP;
        ProgressCallback combined = callback.andThen(listeners::onProgress);

        BackupRecord record = newRecord(job, requested);
        listeners.onStarted(job.getName(), record);
        record.setStatus(BackupStatus.RUNNING);

        try (RunWatchdog watchdog = RunWatchdog.start(
                job.getName(), job.getTimeout(), runLimit, cancelled, Thread.currentThread())) {
            return execute(job, record, requested, combined, cancelled, watchdog);
        }
    }

    private BackupRecord execute(BackupJob job, BackupRecord record, BackupType requested,
                                 ProgressCallback progress, AtomicBoolean cancelled,
                                 RunWatchdog watchdog) {
        int attempts = job.getMaxRetries() + 1;
        for (int attempt = 1; ; attempt++) {
            if (attempt > 1) {
                log.info("Retrying the dump of job '{}' (attempt {} of {})", job.getName(), attempt, attempts);
                progress.report(job.getName(), BackupPhase.PREPARING,
                        ProgressStep.RETRYING_DUMP.with(attempt, attempts));
                if (!sleepBetweenRetries(job, cancelled)) {
                    return finishStopped(job, record, progress, watchdog);
                }
            }
            if (cancelled.get()) {
                return finishStopped(job, record, progress, watchdog);
            }

            Path workDir = null;
            boolean staged = false;
            try {
                record.setErrorMessage(null);
                record.setType(requested);
                record.setBaseRecordId(null);
                BackupType type = requested;

                progress.report(job.getName(), BackupPhase.PREPARING, ProgressStep.VALIDATING.with());
                BackupSource source = job.getSource();
                source.validate();
                initDestinations(job);

                BackupRecord baseRecord = resolveBaseRecord(job, type).orElse(null);
                if (type.requiresChain() && baseRecord != null && isFullBackupDue(job)) {
                    // Ending the chain here is what lets retention prune the previous one.
                    log.info("Job '{}' takes a FULL backup every {} runs; this run starts a new chain",
                            job.getName(), job.getFullEvery());
                    baseRecord = null;
                    type = BackupType.FULL;
                    record.setType(BackupType.FULL);
                } else if (type.requiresChain() && baseRecord == null) {
                    log.info("No base backup for job '{}'; promoting this run to FULL", job.getName());
                    type = BackupType.FULL;
                    record.setType(BackupType.FULL);
                }
                if (baseRecord != null) {
                    record.setBaseRecordId(baseRecord.getId());
                }

                workDir = Files.createDirectories(
                        workRoot.resolve("run-" + record.getId()));

                String artifactName = FileNames.artifactName(
                        job.getName(), record.getStartedAt(), zone,
                        source.defaultExtension(),
                        job.getCompressor().extension(),
                        job.getEncryptor().extension());
                record.setFileName(artifactName);
                record.setCompressorId(job.getCompressor().id());
                record.setEncrypted(job.getEncryptor().isEnabled());

                Path staging = workDir.resolve(artifactName);

                // --- dump -> compress -> encrypt -> digest -> staging file ---
                progress.report(job.getName(), BackupPhase.DUMPING,
                        ProgressStep.READING_SOURCE.with(source.describe()));
                long rawBytes;
                watchdog.enterGuarded();
                try {
                    rawBytes = writeArtifact(job, source, type, baseRecord, staging, record,
                            progress, cancelled, watchdog);
                } finally {
                    watchdog.exitGuarded();
                }
                staged = true;
                if (attempt > 1) {
                    record.putAttribute(ATTR_DUMP_ATTEMPTS, String.valueOf(attempt));
                }

                if (cancelled.get()) {
                    return finishStopped(job, record, progress, watchdog);
                }

                record.setRawSize(rawBytes);
                record.setStoredSize(Files.size(staging));
                log.info("Job '{}' produced {} ({} raw, {} stored)", job.getName(), artifactName,
                        FileNames.humanSize(rawBytes), FileNames.humanSize(record.getStoredSize()));

                // --- fan out to destinations, then check what they hold ---
                watchdog.enterGuarded();
                try {
                    uploadToDestinations(job, record, staging, progress, cancelled);
                    if (cancelled.get()) {
                        return finishStopped(job, record, progress, watchdog);
                    }

                    applyStatus(job, record);

                    if (record.getStatus().isRestorable() && job.isVerifyAfterStore()) {
                        progress.report(job.getName(), BackupPhase.VERIFYING,
                                ProgressStep.VERIFYING_COPIES.with());
                        verifyStoredCopies(job, record, workDir, progress);
                        // Verification may have invalidated copies; recompute the status.
                        applyStatus(job, record);
                    }
                } finally {
                    watchdog.exitGuarded();
                }
                if (watchdog.timedOut()) {
                    return finishStopped(job, record, progress, watchdog);
                }
                watchdog.disarm();

                record.setFinishedAt(clock.instant());
                saveQuietly(record);

                if (record.getStatus().isRestorable()) {
                    publishManifests(job, record, workDir);
                    progress.report(job.getName(), BackupPhase.APPLYING_RETENTION,
                            ProgressStep.APPLYING_RETENTION.with());
                    applyRetention(job);
                    progress.report(job.getName(), BackupPhase.DONE, ProgressStep.BACKUP_COMPLETE.with());
                    listeners.onCompleted(record);
                } else {
                    progress.report(job.getName(), BackupPhase.FAILED, ProgressStep.BACKUP_FAILED.with());
                    listeners.onFailed(record, new BackupException(
                            record.getErrorMessage() != null ? record.getErrorMessage() : "Backup failed"));
                }
                return record;

            } catch (InterruptedException e) {
                if (!cancelled.get()) {
                    // Not an interrupt this run asked for: whoever sent it still needs to see it.
                    Thread.currentThread().interrupt();
                }
                return finishStopped(job, record, progress, watchdog);
            } catch (Exception e) {
                if (cancelled.get()) {
                    // The source failed because it was stopped, and that is the outcome.
                    return finishStopped(job, record, progress, watchdog);
                }
                // Only the dump is worth repeating from the start: once the artifact is staged,
                // uploads have retried on their own, and a configuration error will not mend.
                boolean retryable = !staged && !(e instanceof BackupException.Configuration);
                if (!retryable || attempt >= attempts) {
                    return finishFailed(job, record, e, progress);
                }
                log.warn("Job '{}': the dump failed on attempt {} of {}: {}",
                        job.getName(), attempt, attempts, e.toString());
            } finally {
                FileNames.deleteQuietly(workDir);
            }
        }
    }

    private boolean sleepBetweenRetries(BackupJob job, AtomicBoolean cancelled) {
        long millis = job.getRetryDelay() != null ? job.getRetryDelay().toMillis() : 0;
        long waited = 0;
        while (waited < millis) {
            if (cancelled.get()) {
                return false;
            }
            try {
                long slice = Math.min(200, millis - waited);
                Thread.sleep(slice);
                waited += slice;
            } catch (InterruptedException e) {
                if (!cancelled.get()) {
                    Thread.currentThread().interrupt();
                }
                return false;
            }
        }
        return !cancelled.get();
    }

    /**
     * Builds the output chain and hands its outermost stream to the source.
     *
     * <p>Order is deliberate. Compression runs before encryption because ciphertext is
     * incompressible, and the digest sits at the very bottom so it covers exactly the
     * bytes that reach storage — which is what a later verification can re-read.
     */
    private long writeArtifact(BackupJob job, BackupSource source, BackupType type,
                               BackupRecord baseRecord, Path staging, BackupRecord record,
                               ProgressCallback progress, AtomicBoolean cancelled,
                               RunWatchdog watchdog) throws Exception {

        BackupContext ctx = new BackupContext(
                job.getName(), type, staging.getParent(), progress, cancelled, baseRecord);

        long rawBytes;
        DigestOutputStream digest;

        try (OutputStream fileOut = Files.newOutputStream(staging)) {
            digest = Checksums.digesting(fileOut, Checksums.DEFAULT_ALGORITHM);
            OutputStream encrypted = job.getEncryptor().encrypt(digest);
            OutputStream compressed = job.getCompressor().compress(encrypted);
            CountingOutputStream counting = new CountingOutputStream(compressed,
                    written -> progress.report(job.getName(), BackupPhase.DUMPING,
                            ProgressStep.READ.with(ProgressMessage.size(written)),
                            written, source.estimateSize()));

            watchdog.watch(ctx);
            try {
                // Sources are documented not to close what they are given, but a wrapper
                // costs nothing and removes the failure mode entirely.
                source.dump(ctx, new NonClosingOutputStream(counting));
            } finally {
                watchdog.watch(null);
                // Closing the outermost stream flushes each stage's trailer in order:
                // the compressor's, then the encryption's last chunk, then the digest.
                counting.close();
            }
            rawBytes = counting.getCount();
        }

        record.setChecksumAlgorithm(Checksums.DEFAULT_ALGORITHM);
        record.setChecksum(Checksums.hex(digest.getMessageDigest()));
        record.getAttributes().putAll(ctx.getProducedAttributes());
        return rawBytes;
    }

    /**
     * Copies the staged artifact to every destination, in rounds.
     *
     * <p>Every destination is tried once; those that refused are tried again after the retry
     * delay, up to {@link BackupJob#getMaxRetries()} more times, from the same staged file. A
     * destination that is down therefore costs waiting, never another dump, and does not delay
     * the healthy ones, which are done in the first round.
     */
    private void uploadToDestinations(BackupJob job, BackupRecord record, Path staging,
                                      ProgressCallback progress, AtomicBoolean cancelled) {

        String remotePath = FileNames.remotePath(job.getPathPrefix(), record.getFileName());
        int rounds = job.getMaxRetries() + 1;

        Map<StorageProvider, StoredLocation> stored = new HashMap<>();
        Map<StorageProvider, Exception> refused = new HashMap<>();
        List<StorageProvider> pending = new ArrayList<>(job.getDestinations());

        rounds:
        for (int round = 1; round <= rounds && !pending.isEmpty(); round++) {
            if (round > 1) {
                log.info("Job '{}': trying {} again (attempt {} of {})", job.getName(),
                        pending.stream().map(StorageProvider::name).toList(), round, rounds);
                if (!sleepBetweenRetries(job, cancelled)) {
                    break;
                }
            }
            List<StorageProvider> failed = new ArrayList<>();
            for (StorageProvider destination : pending) {
                if (cancelled.get()) {
                    break rounds;
                }
                progress.report(job.getName(), BackupPhase.UPLOADING, round == 1
                        ? ProgressStep.STORING.with(destination.name())
                        : ProgressStep.STORING_AGAIN.with(destination.name(), round, rounds));
                try {
                    String path = destination.store(staging, remotePath, progress);
                    stored.put(destination, StoredLocation.success(
                            destination.name(), path, record.getStoredSize()));
                    refused.remove(destination);
                    log.info("Job '{}' stored on '{}' at {}", job.getName(), destination.name(), path);
                } catch (Exception e) {
                    // One unreachable destination must not discard copies that did succeed.
                    log.warn("Job '{}' could not store on '{}' (attempt {} of {}): {}",
                            job.getName(), destination.name(), round, rounds, e.toString());
                    refused.put(destination, e);
                    failed.add(destination);
                }
            }
            pending = failed;
        }

        // Recorded in the job's order, whatever round each copy landed in.
        for (StorageProvider destination : job.getDestinations()) {
            StoredLocation location = stored.get(destination);
            if (location != null) {
                record.addLocation(location);
            } else if (refused.containsKey(destination)) {
                log.error("Job '{}' gave up on '{}': {}", job.getName(), destination.name(),
                        refused.get(destination).toString());
                record.addLocation(StoredLocation.failure(
                        destination.name(), remotePath, rootMessage(refused.get(destination))));
            }
        }
    }

    private void applyStatus(BackupJob job, BackupRecord record) {
        long available = record.availableLocations().size();
        int total = job.getDestinations().size();

        if (available == 0) {
            record.setStatus(BackupStatus.FAILED);
            record.setErrorMessage(firstFailureMessage(record)
                    .orElse("No destination accepted the backup"));
        } else if (available < total) {
            if (job.isRequireAllDestinations()) {
                record.setStatus(BackupStatus.FAILED);
                record.setErrorMessage(firstFailureMessage(record)
                        .orElse("Not every destination accepted the backup"));
            } else {
                record.setStatus(BackupStatus.PARTIAL);
                record.setErrorMessage(firstFailureMessage(record).orElse(null));
            }
        } else {
            record.setStatus(BackupStatus.SUCCESS);
            record.setErrorMessage(null);
        }
    }

    private Optional<String> firstFailureMessage(BackupRecord record) {
        return record.getLocations().stream()
                .filter(l -> !l.isAvailable())
                .map(l -> l.getProviderName() + ": " + l.getFailureMessage())
                .findFirst();
    }

    /**
     * Re-downloads each stored copy and compares its checksum.
     *
     * <p>This is the step that turns "the upload call returned" into "the bytes are really
     * there and really correct" — the difference that matters on the day a restore is
     * needed. It costs a full download per destination, so it is worth switching off for
     * very large artifacts on metered links.
     */
    private void verifyStoredCopies(BackupJob job, BackupRecord record, Path workDir,
                                    ProgressCallback progress) {
        for (StoredLocation location : record.getLocations()) {
            if (!location.isAvailable()) {
                continue;
            }
            StorageProvider provider = findProvider(job, location.getProviderName());
            if (provider == null) {
                continue;
            }
            Path temp = workDir.resolve("verify-" + location.getProviderName() + ".tmp");
            try {
                provider.fetch(location.getPath(), temp, progress);
                String actual = Checksums.ofFile(temp, record.getChecksumAlgorithm());
                if (!Checksums.matches(record.getChecksum(), actual)) {
                    location.markUnavailable("Checksum mismatch after upload; the stored copy is corrupt");
                    log.error("Verification failed for {} on {}: expected {} but read {}",
                            record.getFileName(), location.getProviderName(),
                            record.getChecksum(), actual);
                } else {
                    log.debug("Verified {} on {}", record.getFileName(), location.getProviderName());
                }
            } catch (Exception e) {
                location.markUnavailable("Verification failed: " + rootMessage(e));
                log.error("Could not verify {} on {}: {}",
                        record.getFileName(), location.getProviderName(), e.toString());
            } finally {
                FileNames.deleteQuietly(temp);
            }
        }
    }

    /**
     * Stores the record beside every copy of the artifact, so the catalog can be rebuilt
     * from a destination after the machine holding it is lost.
     *
     * <p>Written last, once verification has settled which copies are good, and only next
     * to those. A manifest that cannot be stored is logged and nothing more: the backup is
     * intact and this catalog still describes it.
     */
    private void publishManifests(BackupJob job, BackupRecord record, Path workDir) {
        Path local = workDir.resolve(record.getFileName() + BackupManifest.SUFFIX);
        try {
            BackupManifest.write(record, local);
        } catch (IOException e) {
            log.warn("Job '{}' could not write the manifest for {}: {}",
                    job.getName(), record.getFileName(), e.toString());
            return;
        }
        String remotePath = manifestPath(job, record);
        for (StoredLocation location : record.availableLocations()) {
            StorageProvider provider = findProvider(job, location.getProviderName());
            if (provider == null) {
                continue;
            }
            try {
                provider.store(local, remotePath, ProgressCallback.NOOP);
            } catch (Exception e) {
                log.warn("Job '{}' could not store the manifest for {} on '{}': {}. That copy restores"
                                + " from this catalog but cannot be re-imported if the catalog is lost.",
                        job.getName(), record.getFileName(), provider.name(), e.toString());
            }
        }
    }

    /**
     * Removes the manifest that belongs to a deleted artifact. Never throws: backups written
     * before manifests existed have none, and a leftover manifest is harmless because a
     * rebuild ignores one with no artifact beside it.
     */
    public void deleteManifestQuietly(BackupJob job, BackupRecord record, StorageProvider provider) {
        if (record.getFileName() == null) {
            return;
        }
        try {
            provider.delete(manifestPath(job, record));
        } catch (Exception e) {
            log.debug("Could not delete the manifest of {} from {}: {}",
                    record.getFileName(), provider.name(), e.toString());
        }
    }

    private static String manifestPath(BackupJob job, BackupRecord record) {
        return FileNames.remotePath(job.getPathPrefix(), record.getFileName() + BackupManifest.SUFFIX);
    }

    private StorageProvider findProvider(BackupJob job, String name) {
        return job.getDestinations().stream()
                .filter(p -> p.name().equals(name))
                .findFirst()
                .orElse(null);
    }

    private void initDestinations(BackupJob job) throws IOException {
        for (StorageProvider destination : job.getDestinations()) {
            destination.init();
        }
    }

    private Optional<BackupRecord> resolveBaseRecord(BackupJob job, BackupType type) {
        if (!type.requiresChain() || catalog == null) {
            return Optional.empty();
        }
        return type == BackupType.DIFFERENTIAL
                ? catalog.findLatestFull(job.getName())
                : catalog.findLatestSuccessful(job.getName());
    }

    /**
     * True once the job has taken {@code fullEvery - 1} chained backups since its last full
     * one, so the next run has to be a full backup.
     */
    private boolean isFullBackupDue(BackupJob job) {
        int fullEvery = job.getFullEvery();
        if (fullEvery <= 0 || catalog == null) {
            return false;
        }
        Optional<BackupRecord> lastFull = catalog.findLatestFull(job.getName());
        if (lastFull.isEmpty()) {
            return false;
        }
        Instant anchor = lastFull.get().getStartedAt();
        long chainedSince = catalog.findByJob(job.getName()).stream()
                .filter(r -> r.getStatus().isRestorable())
                .filter(r -> r.getStartedAt().isAfter(anchor))
                .count();
        return chainedSince >= fullEvery - 1;
    }

    /**
     * Deletes what the policy selects, on every destination, then drops the catalog entry.
     *
     * <p>Whatever the policy selects, a backup that a kept one still restores through is
     * left alone: see {@link ChainGuard}.
     */
    public int applyRetention(BackupJob job) {
        if (catalog == null || job.getRetention() == null) {
            return 0;
        }
        List<BackupRecord> existing = catalog.findByJob(job.getName());
        List<BackupRecord> selected = job.getRetention().selectForDeletion(existing, clock);
        List<BackupRecord> doomed = ChainGuard.withoutNeededBases(existing, selected);

        int spared = selected.size() - doomed.size();
        if (spared > 0) {
            log.info("Retention: keeping {} backup(s) of job '{}' that newer backups restore through{}",
                    spared, job.getName(),
                    job.getFullEvery() > 0 ? "" : "; set fullEvery(...) on the job so chains end"
                            + " and old backups can be pruned");
        }
        if (doomed.isEmpty()) {
            return 0;
        }

        int deleted = 0;
        for (BackupRecord record : doomed) {
            boolean allRemoved = true;
            for (StoredLocation location : record.getLocations()) {
                StorageProvider provider = job.getDestinations().stream()
                        .filter(p -> p.name().equals(location.getProviderName()))
                        .findFirst().orElse(null);
                if (provider == null) {
                    // The destination is no longer configured; leave its copy untouched
                    // rather than orphaning a file we cannot see.
                    log.warn("Retention: destination '{}' is not configured, leaving {} in place",
                            location.getProviderName(), location.getPath());
                    allRemoved = false;
                    continue;
                }
                try {
                    provider.delete(location.getPath());
                    deleteManifestQuietly(job, record, provider);
                } catch (Exception e) {
                    log.warn("Retention: could not delete {} from {}: {}",
                            location.getPath(), location.getProviderName(), e.toString());
                    allRemoved = false;
                }
            }
            if (allRemoved) {
                catalog.delete(record.getId());
                deleted++;
                listeners.onDeleted(record, job.getRetention().describe());
            }
        }
        if (deleted > 0) {
            log.info("Retention removed {} backup(s) for job '{}' ({})",
                    deleted, job.getName(), job.getRetention().describe());
        }
        return deleted;
    }

    private BackupRecord newRecord(BackupJob job, BackupType type) {
        BackupRecord record = new BackupRecord();
        record.setJobName(job.getName());
        record.setSourceType(job.getSource().type());
        record.setType(type);
        record.setStartedAt(clock.instant());
        return record;
    }

    /** Ends a run that was cancelled, or stopped by its timeout, which counts as a failure. */
    private BackupRecord finishStopped(BackupJob job, BackupRecord record, ProgressCallback progress,
                                       RunWatchdog watchdog) {
        if (!watchdog.timedOut()) {
            return finishCancelled(record);
        }
        String message = watchdog.timeoutMessage();
        log.error("Backup job '{}' failed: {}", job.getName(), message);
        record.setStatus(BackupStatus.FAILED);
        record.setFinishedAt(clock.instant());
        record.setErrorMessage(message);
        saveQuietly(record);
        progress.report(job.getName(), BackupPhase.FAILED, ProgressStep.FAILURE.with(message));
        listeners.onFailed(record, new BackupException(message, null, job.getName()));
        return record;
    }

    private BackupRecord finishFailed(BackupJob job, BackupRecord record, Exception e,
                                      ProgressCallback progress) {
        log.error("Backup job '{}' failed: {}", job.getName(), e.toString(), e);
        record.setStatus(BackupStatus.FAILED);
        record.setFinishedAt(clock.instant());
        record.setErrorMessage(rootMessage(e));
        saveQuietly(record);
        progress.report(job.getName(), BackupPhase.FAILED, ProgressStep.FAILURE.with(rootMessage(e)));
        listeners.onFailed(record, e);
        return record;
    }

    private BackupRecord finishCancelled(BackupRecord record) {
        record.setStatus(BackupStatus.CANCELLED);
        record.setFinishedAt(clock.instant());
        record.setErrorMessage("Cancelled by request");
        saveQuietly(record);
        listeners.onCancelled(record);
        return record;
    }

    private void saveQuietly(BackupRecord record) {
        if (catalog == null) {
            return;
        }
        try {
            catalog.save(record);
        } catch (RuntimeException e) {
            log.error("Could not write the catalog entry for {}: {}", record.getFileName(), e.toString(), e);
        }
    }

    static String rootMessage(Throwable t) {
        Throwable current = t;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message != null && !message.isBlank()
                ? current.getClass().getSimpleName() + ": " + message
                : current.getClass().getSimpleName();
    }

    public Instant now() {
        return clock.instant();
    }
}
