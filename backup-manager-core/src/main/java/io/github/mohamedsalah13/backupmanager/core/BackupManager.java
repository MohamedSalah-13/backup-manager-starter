package io.github.mohamedsalah13.backupmanager.core;

import io.github.mohamedsalah13.backupmanager.core.api.BackupCatalog;
import io.github.mohamedsalah13.backupmanager.core.api.BackupListener;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.catalog.CatalogRebuilder;
import io.github.mohamedsalah13.backupmanager.core.catalog.JsonFileCatalog;
import io.github.mohamedsalah13.backupmanager.core.engine.BackupEngine;
import io.github.mohamedsalah13.backupmanager.core.engine.ListenerDispatcher;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.schedule.BackupScheduler;
import io.github.mohamedsalah13.backupmanager.core.util.FileNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The single entry point most applications need.
 *
 * <p>Holds the jobs, the catalog, the scheduler and the worker pool, and exposes backup,
 * restore, history and retention as ordinary method calls. Build one per application and
 * keep it for the process lifetime.
 *
 * <pre>{@code
 * BackupManager manager = BackupManager.builder()
 *         .storageRoot(Path.of("C:/AppData/backups"))
 *         .job(BackupJob.builder("main-db")
 *                 .source(new MySqlBackupSource(config))
 *                 .destination(new LocalStorageProvider(Path.of("D:/backups")))
 *                 .encryptWithPassword(secret)
 *                 .dailyAt(2, 30)
 *                 .retention(RetentionRule.gfs(7, 4, 12, 0))
 *                 .build())
 *         .build();
 *
 * manager.start();
 * BackupRecord record = manager.backupNow("main-db");
 * }</pre>
 *
 * <p>A job does one thing at a time. While it is backing up or restoring, another backup or
 * restore of the same job is refused with {@link BackupException.Busy} instead of being run
 * alongside it: two dumps would write the same artifact, and a restore would overwrite the
 * data being dumped. Different jobs run side by side as before.
 */
public class BackupManager implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BackupManager.class);

    /**
     * How long past its wait a backup at shutdown is given to stop before the call stops waiting
     * for it: the watchdog interrupts a run five seconds after stopping it, and the run then
     * records its outcome.
     */
    static final Duration SHUTDOWN_STOP_GRACE = Duration.ofSeconds(10);

    private final Map<String, BackupJob> jobs = new ConcurrentHashMap<>();
    /** What each busy job is doing. A job is absent while idle. */
    private final Map<String, Activity> active = new ConcurrentHashMap<>();
    private final BackupCatalog catalog;
    private final ListenerDispatcher listeners;
    private final BackupEngine backupEngine;
    private final RestoreEngine restoreEngine;
    private final CatalogRebuilder catalogRebuilder;
    private final BackupScheduler scheduler;
    private final BackupScheduler restoreTestScheduler;
    private final ExecutorService workers;
    private final Path workRoot;
    private final boolean ownsExecutor;

    private volatile boolean started;

    private BackupManager(Builder b) {
        this.catalog = b.catalog;
        this.listeners = new ListenerDispatcher();
        b.listeners.forEach(this.listeners::add);
        this.workRoot = b.workRoot;
        this.backupEngine = new BackupEngine(catalog, listeners, workRoot, b.clock);
        this.restoreEngine = new RestoreEngine(catalog, listeners, workRoot, b.clock);
        this.catalogRebuilder = new CatalogRebuilder(catalog, workRoot);
        this.ownsExecutor = b.executor == null;
        this.workers = b.executor != null ? b.executor : defaultExecutor(b.parallelism);
        this.scheduler = new BackupScheduler(this::runScheduled, b.clock,
                jobName -> catalog.findLatestSuccessful(jobName).map(BackupRecord::getStartedAt));
        this.restoreTestScheduler = new BackupScheduler(this::runScheduledRestoreTest, b.clock,
                jobName -> lastRestoreTest(jobName).map(RestoreTest::testedAt),
                BackupJob::getRestoreTestSchedule, "Restore test of job", "restore test");
        b.jobs.forEach(job -> jobs.put(job.getName(), job));
    }

    public static Builder builder() {
        return new Builder();
    }

    private static ExecutorService defaultExecutor(int parallelism) {
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "backup-worker-" + counter.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
        return Executors.newFixedThreadPool(Math.max(1, parallelism), factory);
    }

    /** Registers scheduled jobs and begins firing them. */
    public void start() {
        if (started) {
            return;
        }
        started = true;
        jobs.values().forEach(scheduler::schedule);
        jobs.values().forEach(restoreTestScheduler::schedule);
        scheduler.start();
        restoreTestScheduler.start();
        log.info("Backup manager started with {} job(s)", jobs.size());
    }

    public boolean isStarted() {
        return started;
    }

    // ---------------------------------------------------------------- jobs

    /** Adds or replaces a job. Safe to call after {@link #start()}. */
    public void registerJob(BackupJob job) {
        jobs.put(job.getName(), job);
        if (started) {
            scheduler.schedule(job);
            // Unbooked first: a replacement job with no restore test must not keep the old one's.
            restoreTestScheduler.unschedule(job.getName());
            restoreTestScheduler.schedule(job);
        }
        log.info("Registered backup job '{}'", job.getName());
    }

    public void removeJob(String jobName) {
        jobs.remove(jobName);
        scheduler.unschedule(jobName);
        restoreTestScheduler.unschedule(jobName);
    }

    public Optional<BackupJob> getJob(String jobName) {
        return Optional.ofNullable(jobs.get(jobName));
    }

    public List<BackupJob> getJobs() {
        return List.copyOf(jobs.values());
    }

    private BackupJob requireJob(String jobName) {
        BackupJob job = jobs.get(jobName);
        if (job == null) {
            throw new BackupException.Configuration(
                    "No backup job named '" + jobName + "'. Registered: " + jobs.keySet());
        }
        return job;
    }

    // ------------------------------------------------------------- backups

    /** Runs a job on the calling thread and returns when it is done. */
    public BackupRecord backupNow(String jobName) {
        return backupNow(jobName, null, ProgressCallback.NOOP);
    }

    /**
     * Runs a job on the calling thread.
     *
     * @throws BackupException.Busy if the job is already backing up or restoring
     */
    public BackupRecord backupNow(String jobName, BackupType type, ProgressCallback progress) {
        BackupJob job = requireJob(jobName);
        Activity activity = claim(jobName, Activity.BACKUP);
        try {
            return backupEngine.run(job, type, progress, activity.cancel());
        } finally {
            release(jobName, activity);
        }
    }

    /**
     * Runs a job on the worker pool. This is what a UI should call: the returned future
     * completes on a background thread, leaving the interface responsive.
     */
    public CompletableFuture<BackupRecord> backupAsync(String jobName) {
        return backupAsync(jobName, null, ProgressCallback.NOOP);
    }

    /**
     * The job is claimed before this returns, so {@link #isRunning} is true at once and a second
     * call is refused at once, with a future that has already failed with
     * {@link BackupException.Busy}. Nothing is queued behind a running job.
     */
    public CompletableFuture<BackupRecord> backupAsync(String jobName, BackupType type,
                                                       ProgressCallback progress) {
        BackupJob job;
        Activity activity;
        try {
            job = requireJob(jobName);
            activity = claim(jobName, Activity.BACKUP);
        } catch (BackupException e) {
            return CompletableFuture.failedFuture(e);
        }
        return submit(jobName, activity, () -> backupEngine.run(job, type, progress, activity.cancel()));
    }

    /**
     * Backs up every job that asks for a backup at shutdown, as the application closes.
     *
     * <p>Call it on the way out, before {@link #close()}: from a JavaFX close request, a shutdown
     * hook, or wherever the application learns that it is closing. The Spring Boot starter calls
     * it when the context closes. Jobs opt in with {@link BackupJob.Builder#backupOnShutdown},
     * and each is handled as {@link #backupOnShutdown(String, Duration)} describes, one after
     * another, with the wait that job asked for.
     *
     * @return the records of the backups this call ran, failed ones included
     */
    public List<BackupRecord> backupOnShutdown() {
        List<BackupRecord> results = new ArrayList<>();
        for (BackupJob job : jobs.values()) {
            if (job.isEnabled() && job.isBackupOnShutdown()) {
                backupOnShutdown(job.getName(), job.getShutdownBackupWait()).ifPresent(results::add);
            }
        }
        return results;
    }

    /** As {@link #backupOnShutdown(String, Duration, ProgressCallback)}, reporting no progress. */
    public Optional<BackupRecord> backupOnShutdown(String jobName, Duration maxWait) {
        return backupOnShutdown(jobName, maxWait, ProgressCallback.NOOP);
    }

    /**
     * Backs up a job as the application closes, waiting at most {@code maxWait} for it.
     *
     * <p>It blocks the calling thread until the backup ends, so call it off the JavaFX
     * application thread while a window is showing, or the window stops responding:
     *
     * <pre>{@code
     * stage.setOnCloseRequest(event -> {
     *     event.consume();
     *     stage.getScene().getRoot().setDisable(true);
     *     Thread.ofPlatform().name("backup-on-close").start(() -> {
     *         manager.backupOnShutdown("main-db", Duration.ofSeconds(30));
     *         Platform.exit();
     *     });
     * });
     * }</pre>
     *
     * <p>A backup still going when {@code maxWait} is up is stopped the way one that overruns the
     * job's timeout is, and recorded as failed. Stopping it usually takes a few seconds more. The
     * job's own timeout applies instead when it is shorter.
     *
     * <p>Whatever happens, this returns no later than {@code maxWait} plus ten seconds. The backup
     * runs on a daemon thread of its own, and if it has not ended by then, the call stops waiting
     * and leaves it to finish in the background, or to end with the process. That covers what the
     * deadline does not: once the copies are stored and verified, the backup is recorded, and
     * writing the manifests and applying retention are not stopped by a deadline, so a destination
     * that hangs there would otherwise hold up closing for good.
     *
     * <p>When the job is already busy, with a scheduled run or a catch-up that started a moment
     * earlier, no second backup is started. This waits for that run instead, within the same
     * {@code maxWait}, and leaves it running if it has not finished by then.
     *
     * @return the record of the backup this call ran, failed or not; empty when the job was busy
     *         and this call waited for the run already in progress instead, or when the backup
     *         had not ended when the call stopped waiting for it
     */
    public Optional<BackupRecord> backupOnShutdown(String jobName, Duration maxWait,
                                                   ProgressCallback progress) {
        if (maxWait == null || maxWait.isZero() || maxWait.isNegative()) {
            throw new BackupException.Configuration(
                    "The wait for a backup at shutdown must be positive but was " + maxWait);
        }
        BackupJob job = requireJob(jobName);
        Activity activity;
        try {
            activity = claim(jobName, Activity.BACKUP);
        } catch (BackupException.Busy e) {
            awaitIdle(jobName, maxWait, e.getMessage());
            return Optional.empty();
        }
        log.info("Backing up job '{}' before the application closes, waiting at most {}", jobName, maxWait);
        CompletableFuture<BackupRecord> outcome = new CompletableFuture<>();
        try {
            Thread.ofPlatform().daemon(true).name("backup-on-shutdown-" + jobName).start(() -> {
                try {
                    outcome.complete(backupEngine.run(job, null, progress, activity.cancel(), maxWait));
                } catch (Throwable t) {
                    outcome.completeExceptionally(t);
                } finally {
                    release(jobName, activity);
                }
            });
        } catch (RuntimeException | Error e) {
            // The thread never started, so nothing else will release the job.
            release(jobName, activity);
            throw e;
        }
        Duration callLimit = maxWait.plus(SHUTDOWN_STOP_GRACE);
        try {
            return Optional.of(outcome.get(callLimit.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            activity.cancel().set(true);
            log.warn("The backup of job '{}' at shutdown has not ended after {}; no longer waiting for it",
                    jobName, callLimit);
            return Optional.empty();
        } catch (InterruptedException e) {
            activity.cancel().set(true);
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new BackupException("The backup of job '" + jobName + "' at shutdown failed", e.getCause());
        }
    }

    /** Waits up to {@code maxWait} for what the job is doing to end. */
    private void awaitIdle(String jobName, Duration maxWait, String busy) {
        Activity current = active.get(jobName);
        if (current == null) {
            return;
        }
        log.info("{}; waiting at most {} for it to finish instead of backing up again at shutdown",
                busy, maxWait);
        try {
            current.done().get(maxWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.warn("The {} of job '{}' is still running after {}; leaving it", current.kind(), jobName, maxWait);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            // Never completed exceptionally; nothing to wait for either way.
        }
    }

    /** Runs every enabled job in sequence, leaving out any that is busy already. */
    public List<BackupRecord> backupAll(ProgressCallback progress) {
        List<BackupRecord> results = new ArrayList<>();
        for (BackupJob job : jobs.values()) {
            if (job.isEnabled()) {
                try {
                    results.add(backupNow(job.getName(), null, progress));
                } catch (BackupException.Busy e) {
                    log.warn("{}; leaving it out of this pass", e.getMessage());
                }
            }
        }
        return results;
    }

    /**
     * Asks whatever the job is doing, a backup or a restore, to stop.
     *
     * <p>A backup stops within moments: the source is told to give up what it is blocked on,
     * and the partly written artifact is discarded. A restore stops between the backups of a
     * chain, which can leave the target partly restored.
     *
     * @return false when the job is not running
     */
    public boolean cancel(String jobName) {
        Activity activity = active.get(jobName);
        if (activity == null) {
            return false;
        }
        activity.cancel().set(true);
        log.info("Cancellation requested for the {} of job '{}'", activity.kind(), jobName);
        return true;
    }

    /** True while the job is backing up or restoring, including while it waits for a worker. */
    public boolean isRunning(String jobName) {
        return active.containsKey(jobName);
    }

    private void runScheduled(BackupJob job) {
        log.info("Scheduled trigger for job '{}'", job.getName());
        try {
            backupNow(job.getName(), job.getDefaultType(), ProgressCallback.NOOP);
        } catch (BackupException.Busy e) {
            log.warn("{}; skipping this scheduled run", e.getMessage());
        } catch (RuntimeException e) {
            log.error("Scheduled backup of '{}' failed: {}", job.getName(), e.toString(), e);
        }
    }

    /** Marks the job busy, or refuses if it already is. */
    private Activity claim(String jobName, String kind) {
        Activity mine = new Activity(kind, Instant.now(), new AtomicBoolean(), new CompletableFuture<>());
        Activity current = active.putIfAbsent(jobName, mine);
        if (current != null) {
            String since = LocalTime.ofInstant(current.since(), ZoneId.systemDefault())
                    .truncatedTo(ChronoUnit.SECONDS).toString();
            throw new BackupException.Busy(jobName, "Job '" + jobName + "' is busy: a "
                    + current.kind() + " started at " + since + " is still running, so this "
                    + kind + " was not started");
        }
        return mine;
    }

    private void release(String jobName, Activity activity) {
        active.remove(jobName, activity);
        activity.done().complete(null);
    }

    /**
     * Runs claimed work on the pool, releasing the claim however it ends.
     *
     * <p>Cancelling the returned future cancels the work. While it still waits for a worker it
     * never runs, so the claim is released here: the work's own cleanup will not run either.
     * Once it has started, the run is asked to stop and releases the claim itself when it does.
     */
    private <T> CompletableFuture<T> submit(String jobName, Activity activity,
                                            java.util.function.Supplier<T> work) {
        // Settles the race between a worker picking the task up and the caller cancelling it:
        // whichever flips this first decides who releases the claim.
        AtomicBoolean started = new AtomicBoolean();
        CompletableFuture<T> future;
        try {
            future = CompletableFuture.supplyAsync(() -> {
                if (!started.compareAndSet(false, true)) {
                    return null;
                }
                try {
                    return work.get();
                } finally {
                    release(jobName, activity);
                }
            }, workers);
        } catch (RuntimeException e) {
            // The pool refused the work (it is shut down); the job must not stay claimed.
            release(jobName, activity);
            throw e;
        }
        future.whenComplete((result, error) -> {
            if (!future.isCancelled()) {
                return;
            }
            if (started.compareAndSet(false, true)) {
                log.info("The queued {} of job '{}' was cancelled before it started", activity.kind(), jobName);
                release(jobName, activity);
            } else {
                activity.cancel().set(true);
            }
        });
        return future;
    }

    /** One job's current backup or restore, the flag that cancels it, and its end. */
    private record Activity(String kind, Instant since, AtomicBoolean cancel, CompletableFuture<Void> done) {
        static final String BACKUP = "backup";
        static final String RESTORE = "restore";
    }

    // ------------------------------------------------------------ restores

    /** Restores a specific backup. Blocks until finished. */
    public void restore(String recordId) {
        restore(recordId, new RestoreEngine.RestoreOptions(), ProgressCallback.NOOP);
    }

    /**
     * Restores a specific backup on the calling thread.
     *
     * @throws BackupException.Busy if the job is already backing up or restoring
     */
    public void restore(String recordId, RestoreEngine.RestoreOptions options,
                        ProgressCallback progress) {
        BackupRecord record = findRecord(recordId);
        BackupJob job = requireJob(record.getJobName());
        Activity activity = claim(job.getName(), Activity.RESTORE);
        try {
            restoreEngine.restore(job, record, options, progress, activity.cancel());
        } finally {
            release(job.getName(), activity);
        }
    }

    private BackupRecord findRecord(String recordId) {
        return catalog.findById(recordId).orElseThrow(() ->
                new BackupException("No backup with id " + recordId + " is in the catalog"));
    }

    /** Restores the most recent successful backup of a job. */
    public void restoreLatest(String jobName, ProgressCallback progress) {
        BackupRecord record = catalog.findLatestSuccessful(jobName).orElseThrow(() ->
                new BackupException("Job '" + jobName + "' has no restorable backup"));
        restore(record.getId(), new RestoreEngine.RestoreOptions(), progress);
    }

    /** As {@link #backupAsync}: the job is claimed before this returns, or the future fails at once. */
    public CompletableFuture<Void> restoreAsync(String recordId,
                                                RestoreEngine.RestoreOptions options,
                                                ProgressCallback progress) {
        BackupRecord record;
        BackupJob job;
        Activity activity;
        try {
            record = findRecord(recordId);
            job = requireJob(record.getJobName());
            activity = claim(job.getName(), Activity.RESTORE);
        } catch (BackupException e) {
            return CompletableFuture.failedFuture(e);
        }
        return submit(job.getName(), activity, () -> {
            restoreEngine.restore(job, record, options, progress, activity.cancel());
            return null;
        });
    }

    /**
     * Reads a backup end to end and decodes it without writing anything, and keeps the result
     * on its record as {@link #testRestore(String, RestoreTest.Method, ProgressCallback)} does.
     *
     * <p>Worth running on a schedule of its own: see {@link BackupJob.Builder#restoreTest}. A
     * backup nobody has ever read is a hypothesis, not a safety net.
     *
     * @return whether the test passed
     */
    public boolean testRestore(String recordId, ProgressCallback progress) {
        return testRestore(recordId, RestoreTest.Method.READ, progress).passed();
    }

    /**
     * Tests whether a backup restores, keeps the result on its record, and tells the listeners
     * ({@link BackupListener#onRestoreTested}).
     *
     * <p>A test changes none of the data the job backs up, so it does not claim the job: the
     * job may back up, and a scheduled backup is never skipped, while a test runs. When the
     * backup is deleted during the test, by retention after such a backup, the result is
     * returned but neither kept nor announced, because the test may have failed for that very
     * reason.
     *
     * @return the result; a failed test is a result, not an exception
     */
    public RestoreTest testRestore(String recordId, RestoreTest.Method method, ProgressCallback progress) {
        BackupRecord record = findRecord(recordId);
        return testAndRecord(requireJob(record.getJobName()), record, method, progress);
    }

    /**
     * Tests the job's latest restorable backup the way its {@linkplain BackupJob#getRestoreTestSchedule()
     * schedule} does, with the job's method.
     *
     * @return the result, or empty when the job has no restorable backup to test
     */
    public Optional<RestoreTest> testLatestRestore(String jobName, ProgressCallback progress) {
        BackupJob job = requireJob(jobName);
        Optional<BackupRecord> latest = catalog.findLatestSuccessful(jobName);
        if (latest.isEmpty()) {
            log.info("Job '{}' has no restorable backup, so there is nothing to test", jobName);
            return Optional.empty();
        }
        return Optional.of(testAndRecord(job, latest.get(), job.getRestoreTestMethod(), progress));
    }

    private RestoreTest testAndRecord(BackupJob job, BackupRecord record, RestoreTest.Method method,
                                      ProgressCallback progress) {
        RestoreTest result = restoreEngine.test(job, record, method, progress);
        Optional<BackupRecord> updated = catalog.update(record.getId(), r -> r.setRestoreTest(result));
        if (updated.isEmpty()) {
            log.info("Backup {} of job '{}' was deleted while it was being tested, so the result ({}) is not kept",
                    record.getFileName(), job.getName(), result.passed() ? "passed" : "failed");
            return result;
        }
        listeners.onRestoreTested(updated.get(), result);
        return result;
    }

    private void runScheduledRestoreTest(BackupJob job) {
        log.info("Scheduled restore test of job '{}'", job.getName());
        try {
            testLatestRestore(job.getName(), ProgressCallback.NOOP);
        } catch (RuntimeException e) {
            log.error("Scheduled restore test of '{}' threw: {}", job.getName(), e.toString(), e);
        }
    }

    /** The most recent test of any of the job's backups, passed or not. */
    public Optional<RestoreTest> lastRestoreTest(String jobName) {
        return catalog.findByJob(jobName).stream()
                .map(BackupRecord::getRestoreTest)
                .filter(java.util.Objects::nonNull)
                .max(Comparator.comparing(RestoreTest::testedAt));
    }

    /** When the job's backups are next tested on their own, if they are. */
    public Optional<ZonedDateTime> nextRestoreTestOf(String jobName) {
        return restoreTestScheduler.nextRunOf(jobName);
    }

    // ------------------------------------------------------------- history

    public List<BackupRecord> history(String jobName) {
        return catalog.findByJob(jobName);
    }

    public List<BackupRecord> allHistory() {
        return catalog.findAll();
    }

    public Optional<BackupRecord> latest(String jobName) {
        return catalog.findLatestSuccessful(jobName);
    }

    public BackupCatalog getCatalog() {
        return catalog;
    }

    /** Deletes a backup from every destination and drops its catalog entry. */
    public boolean deleteBackup(String recordId) {
        BackupRecord record = catalog.findById(recordId).orElse(null);
        if (record == null) {
            return false;
        }
        BackupJob job = jobs.get(record.getJobName());
        if (job == null) {
            throw new BackupException.Configuration(
                    "Cannot delete backups of job '" + record.getJobName() + "' because it is not registered");
        }
        boolean allRemoved = true;
        for (var location : record.getLocations()) {
            var provider = job.getDestinations().stream()
                    .filter(p -> p.name().equals(location.getProviderName()))
                    .findFirst().orElse(null);
            if (provider == null) {
                allRemoved = false;
                continue;
            }
            try {
                provider.delete(location.getPath());
                backupEngine.deleteManifestQuietly(job, record, provider);
            } catch (IOException e) {
                log.warn("Could not delete {} from {}: {}",
                        location.getPath(), provider.name(), e.toString());
                allRemoved = false;
            }
        }
        if (allRemoved) {
            catalog.delete(recordId);
            listeners.onDeleted(record, "deleted on request");
        }
        return allRemoved;
    }

    // ------------------------------------------------------ catalog rebuild

    /**
     * Rebuilds this job's catalog entries from the manifests stored beside its backups, on
     * every destination the job is configured with.
     *
     * <p>This is the way back after the machine that held the catalog is lost: register the
     * same job against the surviving destination — same name, and the same encryption
     * password if it had one — call this, then restore as usual. Entries the catalog already
     * has are left alone, so it is safe to call at any time.
     */
    public CatalogRebuilder.Result importFromDestinations(String jobName) {
        return catalogRebuilder.rebuild(requireJob(jobName));
    }

    /** As {@link #importFromDestinations(String)}, for every registered job. */
    public CatalogRebuilder.Result importFromDestinations() {
        CatalogRebuilder.Result total = CatalogRebuilder.Result.EMPTY;
        for (BackupJob job : jobs.values()) {
            total = total.plus(catalogRebuilder.rebuild(job));
        }
        return total;
    }

    /**
     * Rebuilds from one specific destination. A copy is only restorable while the job has a
     * destination with the same {@link StorageProvider#name()}, since that is how a restore
     * finds where to download from.
     */
    public CatalogRebuilder.Result importFromDestination(String jobName, StorageProvider provider) {
        return catalogRebuilder.rebuild(requireJob(jobName), provider);
    }

    /** Runs the retention policy for one job outside its normal post-backup pass. */
    public int applyRetention(String jobName) {
        return backupEngine.applyRetention(requireJob(jobName));
    }

    // ----------------------------------------------------------- scheduling

    public Optional<ZonedDateTime> nextRunOf(String jobName) {
        return scheduler.nextRunOf(jobName);
    }

    public Map<String, ZonedDateTime> upcomingRuns() {
        return scheduler.upcomingRuns();
    }

    public BackupScheduler getScheduler() {
        return scheduler;
    }

    // ------------------------------------------------------------ listeners

    public void addListener(BackupListener listener) {
        listeners.add(listener);
    }

    public void removeListener(BackupListener listener) {
        listeners.remove(listener);
    }

    // -------------------------------------------------------------- status

    /** One-line health summary per job, for a dashboard or an Actuator endpoint. */
    public Map<String, JobStatus> status() {
        Map<String, JobStatus> result = new LinkedHashMap<>();
        for (BackupJob job : jobs.values()) {
            List<BackupRecord> records = catalog.findByJob(job.getName());
            Optional<BackupRecord> last = records.stream().findFirst();
            result.put(job.getName(), new JobStatus(
                    job.getName(),
                    job.isEnabled(),
                    isRunning(job.getName()),
                    last.map(BackupRecord::getStatus).orElse(null),
                    last.map(BackupRecord::getStartedAt).orElse(null),
                    scheduler.nextRunOf(job.getName()).orElse(null),
                    records.size(),
                    records.stream()
                            .map(BackupRecord::getRestoreTest)
                            .filter(java.util.Objects::nonNull)
                            .max(Comparator.comparing(RestoreTest::testedAt))
                            .orElse(null)));
        }
        return result;
    }

    /**
     * Snapshot of one job's health.
     *
     * @param lastRestoreTest the most recent test of any of its backups, or null when none has
     *                        been tested
     */
    public record JobStatus(
            String jobName,
            boolean enabled,
            boolean running,
            io.github.mohamedsalah13.backupmanager.core.model.BackupStatus lastStatus,
            java.time.Instant lastRun,
            ZonedDateTime nextRun,
            int totalBackups,
            RestoreTest lastRestoreTest) {

        /** As the canonical constructor, with no restore test. */
        public JobStatus(String jobName, boolean enabled, boolean running,
                         io.github.mohamedsalah13.backupmanager.core.model.BackupStatus lastStatus,
                         java.time.Instant lastRun, ZonedDateTime nextRun, int totalBackups) {
            this(jobName, enabled, running, lastStatus, lastRun, nextRun, totalBackups, null);
        }
    }

    @Override
    public void close() {
        log.info("Shutting down the backup manager");
        scheduler.close();
        restoreTestScheduler.close();
        if (ownsExecutor) {
            workers.shutdown();
            try {
                if (!workers.awaitTermination(60, TimeUnit.SECONDS)) {
                    workers.shutdownNow();
                }
            } catch (InterruptedException e) {
                workers.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        try {
            catalog.close();
        } catch (Exception e) {
            log.warn("Could not close the catalog cleanly: {}", e.toString());
        }
        started = false;
    }

    public static final class Builder {

        private final List<BackupJob> jobs = new ArrayList<>();
        private final List<BackupListener> listeners = new ArrayList<>();
        private BackupCatalog catalog;
        private Path workRoot;
        private ExecutorService executor;
        private int parallelism = 2;
        private java.time.Clock clock = java.time.Clock.systemDefaultZone();

        /**
         * Convenience for the common layout: the catalog goes in {@code root/catalog.json}
         * and scratch files in {@code root/work}.
         */
        public Builder storageRoot(Path root) {
            this.catalog = new JsonFileCatalog(root.resolve("catalog.json"));
            this.workRoot = root.resolve("work");
            return this;
        }

        public Builder catalog(BackupCatalog catalog) {
            this.catalog = catalog;
            return this;
        }

        /**
         * Directory for staging artifacts before upload. It needs room for the largest
         * artifact the biggest job will produce.
         */
        public Builder workDirectory(Path workRoot) {
            this.workRoot = workRoot;
            return this;
        }

        public Builder job(BackupJob job) {
            this.jobs.add(job);
            return this;
        }

        public Builder jobs(List<BackupJob> jobs) {
            this.jobs.addAll(jobs);
            return this;
        }

        public Builder listener(BackupListener listener) {
            this.listeners.add(listener);
            return this;
        }

        /** How many jobs may run at once via the async methods. */
        public Builder parallelism(int parallelism) {
            this.parallelism = parallelism;
            return this;
        }

        /** Supplies an existing pool instead of creating one; the caller keeps ownership. */
        public Builder executor(ExecutorService executor) {
            this.executor = executor;
            return this;
        }

        /** Overrides the clock, for deterministic tests of scheduling and retention. */
        public Builder clock(java.time.Clock clock) {
            this.clock = clock;
            return this;
        }

        public BackupManager build() {
            if (catalog == null) {
                throw new BackupException.Configuration(
                        "A catalog is required; call storageRoot(...) or catalog(...)");
            }
            if (workRoot == null) {
                workRoot = Path.of(System.getProperty("java.io.tmpdir"), "backup-manager-work");
            }
            try {
                Files.createDirectories(workRoot);
                // Scratch files hold decrypted plaintext for the length of a run, so a
                // leftover directory from a crashed process is worth clearing at startup.
                clearStaleWorkDirs(workRoot);
            } catch (IOException e) {
                throw new BackupException.Configuration(
                        "Could not create the work directory at " + workRoot, e);
            }
            return new BackupManager(this);
        }

        private void clearStaleWorkDirs(Path root) throws IOException {
            try (var children = Files.list(root)) {
                children.filter(Files::isDirectory)
                        .filter(p -> {
                            String name = p.getFileName().toString();
                            return name.startsWith("run-") || name.startsWith("restore-");
                        })
                        .forEach(FileNames::deleteQuietly);
            }
        }
    }
}
