package io.github.mohamedsalah13.backupmanager.core.schedule;

import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Fires jobs on their schedules.
 *
 * <p>Each job is scheduled one run at a time — the next fire time is computed only after
 * the current one finishes. A fixed-rate executor would instead queue up every tick missed
 * while a long backup was running and then fire them back to back, which is the opposite
 * of what anyone wants from a nightly dump that overran.
 *
 * <p>A job whose schedule {@linkplain Schedule#catchUpIfMissed(boolean) catches up} is checked
 * when it is first booked, at {@link #start()} or when it is scheduled while the scheduler runs:
 * if its last successful backup is older than the last time the schedule fell due, its first
 * run is booked shortly after instead of at the next due time.
 */
public class BackupScheduler implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BackupScheduler.class);

    private final ScheduledExecutorService executor;
    private final Consumer<BackupJob> runner;
    private final Clock clock;
    private final Function<String, Optional<Instant>> lastSuccessfulBackup;
    private final Function<BackupJob, Schedule> scheduleOf;
    /** What a run is called in the log: "Job" for backups. */
    private final String label;
    /** What the last-run lookup reports, for the log: "successful backup" for backups. */
    private final String lastRunName;
    private final Map<String, Scheduled> scheduled = new ConcurrentHashMap<>();
    private volatile boolean running;

    /**
     * A scheduler with no record of past backups: a job that catches up a missed run counts as
     * never backed up, so it runs shortly after every start.
     */
    public BackupScheduler(Consumer<BackupJob> runner) {
        this(runner, defaultExecutor());
    }

    /** As {@link #BackupScheduler(Consumer)}, firing on the given executor. */
    public BackupScheduler(Consumer<BackupJob> runner, ScheduledExecutorService executor) {
        this(runner, executor, Clock.systemDefaultZone(), jobName -> Optional.empty());
    }

    /**
     * @param clock                the time runs are booked against
     * @param lastSuccessfulBackup when a job's latest successful backup started, by job name;
     *                             empty when it has none. Read only to decide whether a missed
     *                             run is caught up.
     */
    public BackupScheduler(Consumer<BackupJob> runner, Clock clock,
                           Function<String, Optional<Instant>> lastSuccessfulBackup) {
        this(runner, defaultExecutor(), clock, lastSuccessfulBackup);
    }

    /** As {@link #BackupScheduler(Consumer, Clock, Function)}, firing on the given executor. */
    public BackupScheduler(Consumer<BackupJob> runner, ScheduledExecutorService executor, Clock clock,
                           Function<String, Optional<Instant>> lastSuccessfulBackup) {
        this(runner, executor, clock, lastSuccessfulBackup, BackupJob::getSchedule, "Job", "successful backup");
    }

    /**
     * A scheduler of something a job does besides backing up, such as testing that its backups
     * restore.
     *
     * @param lastRun    when it last ran for a job, by job name, read only to decide whether a
     *                   missed run is caught up
     * @param scheduleOf which of the job's schedules this scheduler follows
     * @param label      what a run is called in the log, such as "Restore test of job"
     * @param lastRunName what {@code lastRun} reports, for the log, such as "restore test"
     */
    public BackupScheduler(Consumer<BackupJob> runner, Clock clock, Function<String, Optional<Instant>> lastRun,
                           Function<BackupJob, Schedule> scheduleOf, String label, String lastRunName) {
        this(runner, defaultExecutor(label.toLowerCase(java.util.Locale.ROOT).replace(' ', '-') + "-scheduler-"),
                clock, lastRun, scheduleOf, label, lastRunName);
    }

    private BackupScheduler(Consumer<BackupJob> runner, ScheduledExecutorService executor, Clock clock,
                            Function<String, Optional<Instant>> lastRun, Function<BackupJob, Schedule> scheduleOf,
                            String label, String lastRunName) {
        this.runner = runner;
        this.executor = executor;
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        this.lastSuccessfulBackup = lastRun != null ? lastRun : jobName -> Optional.empty();
        this.scheduleOf = scheduleOf;
        this.label = label;
        this.lastRunName = lastRunName;
    }

    private static ScheduledExecutorService defaultExecutor() {
        return defaultExecutor("backup-scheduler-");
    }

    private static ScheduledExecutorService defaultExecutor(String threadPrefix) {
        AtomicInteger counter = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, threadPrefix + counter.incrementAndGet());
            // Daemon: a scheduler must never be the reason a desktop app refuses to exit.
            t.setDaemon(true);
            return t;
        };
        return Executors.newScheduledThreadPool(2, factory);
    }

    public void start() {
        running = true;
        log.info("Backup scheduler started with {} job(s)", scheduled.size());
        scheduled.values().forEach(entry -> scheduleNext(entry, true));
    }

    /** Registers a job. Manual and disabled jobs are accepted but never fire on their own. */
    public void schedule(BackupJob job) {
        if (!job.isEnabled()) {
            log.debug("{} '{}' is disabled and will not be scheduled", label, job.getName());
            return;
        }
        Schedule schedule = scheduleOf.apply(job);
        if (schedule == null || !schedule.isAutomatic()) {
            log.debug("{} '{}' is manual and will not be scheduled", label, job.getName());
            return;
        }
        Scheduled entry = new Scheduled(job);
        Scheduled previous = scheduled.put(job.getName(), entry);
        if (previous != null) {
            previous.cancel();
        }
        if (running) {
            scheduleNext(entry, true);
        }
    }

    public void unschedule(String jobName) {
        Scheduled entry = scheduled.remove(jobName);
        if (entry != null) {
            entry.cancel();
            log.debug("Unscheduled job '{}'", jobName);
        }
    }

    /**
     * Books the job's next run.
     *
     * @param first true when the job is booked afresh rather than after a run: a fixed interval
     *              then waits its initial delay, and a missed run may be caught up
     */
    private void scheduleNext(Scheduled entry, boolean first) {
        if (!running) {
            return;
        }
        Schedule schedule = scheduleOf.apply(entry.job);
        ZonedDateTime now = ZonedDateTime.now(clock);
        ZonedDateTime next = first && schedule.getKind() == Schedule.Kind.FIXED_INTERVAL
                ? now.plus(schedule.firstDelay())
                : schedule.nextRun(now);
        if (next == null) {
            log.warn("{} '{}' has a schedule that never fires; leaving it unscheduled",
                    label, entry.job.getName());
            return;
        }

        String missed = null;
        if (first && schedule.isCatchUpIfMissed()) {
            ZonedDateTime catchUp = now.plus(schedule.getCatchUpDelay());
            // When the schedule fires first anyway, that run is the catch-up.
            if (catchUp.isBefore(next)) {
                missed = missedRun(entry.job, now);
                if (missed != null) {
                    next = catchUp;
                }
            }
        }

        long delayMillis = Math.max(0, Duration.between(now, next).toMillis());
        entry.nextRun = next;
        entry.future = executor.schedule(() -> fire(entry), delayMillis, TimeUnit.MILLISECONDS);

        if (missed != null) {
            log.info("{} '{}' missed a run: {}. Catching up at {} (in {})",
                    label, entry.job.getName(), missed, next, humanDelay(delayMillis));
        } else {
            log.info("{} '{}' scheduled for {} (in {})",
                    label, entry.job.getName(), next, humanDelay(delayMillis));
        }
    }

    /**
     * Why the job's schedule fell due with no successful backup since, or null when it did not.
     * A job that has never backed up successfully has missed its run.
     */
    private String missedRun(BackupJob job, ZonedDateTime now) {
        Optional<Instant> last;
        try {
            last = lastSuccessfulBackup.apply(job.getName());
        } catch (RuntimeException e) {
            log.warn("Could not read the last {} of job '{}', so no missed run is caught up: {}",
                    lastRunName, job.getName(), e.toString());
            return null;
        }
        if (last == null || last.isEmpty()) {
            return "it has no " + lastRunName + " yet";
        }
        ZonedDateTime lastStarted = last.get().atZone(now.getZone());
        ZonedDateTime due = scheduleOf.apply(job).nextRun(lastStarted);
        if (due == null || due.isAfter(now)) {
            return null;
        }
        return "it was due at " + due + ", and its last " + lastRunName + " started at " + lastStarted;
    }

    private void fire(Scheduled entry) {
        try {
            if (!running) {
                return;
            }
            if (entry.inFlight) {
                log.warn("{} '{}' is still running from its previous trigger; skipping this one",
                        label, entry.job.getName());
                return;
            }
            entry.inFlight = true;
            entry.lastRun = ZonedDateTime.now(clock);
            try {
                runner.accept(entry.job);
            } finally {
                entry.inFlight = false;
            }
        } catch (RuntimeException e) {
            // Never let a failure stop the schedule; the next run must still be booked.
            log.error("Scheduled run of {} '{}' threw: {}", label.toLowerCase(java.util.Locale.ROOT),
                    entry.job.getName(), e.toString(), e);
        } finally {
            scheduleNext(entry, false);
        }
    }

    /** Next fire time for a job, if it is scheduled. */
    public Optional<ZonedDateTime> nextRunOf(String jobName) {
        return Optional.ofNullable(scheduled.get(jobName)).map(s -> s.nextRun);
    }

    public Optional<ZonedDateTime> lastRunOf(String jobName) {
        return Optional.ofNullable(scheduled.get(jobName)).map(s -> s.lastRun);
    }

    public boolean isRunning(String jobName) {
        Scheduled entry = scheduled.get(jobName);
        return entry != null && entry.inFlight;
    }

    public Map<String, ZonedDateTime> upcomingRuns() {
        Map<String, ZonedDateTime> result = new java.util.LinkedHashMap<>();
        scheduled.forEach((name, entry) -> {
            if (entry.nextRun != null) {
                result.put(name, entry.nextRun);
            }
        });
        return result;
    }

    public boolean isStarted() {
        return running;
    }

    public void stop() {
        running = false;
        scheduled.values().forEach(Scheduled::cancel);
        log.info("Backup scheduler stopped");
    }

    @Override
    public void close() {
        stop();
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static String humanDelay(long millis) {
        Duration d = Duration.ofMillis(millis);
        if (d.toHours() > 0) {
            return d.toHours() + "h " + d.toMinutesPart() + "m";
        }
        if (d.toMinutes() > 0) {
            return d.toMinutes() + "m " + d.toSecondsPart() + "s";
        }
        return d.toSeconds() + "s";
    }

    /** Mutable per-job scheduling state. */
    private static final class Scheduled {

        final BackupJob job;
        volatile ScheduledFuture<?> future;
        volatile ZonedDateTime nextRun;
        volatile ZonedDateTime lastRun;
        volatile boolean inFlight;

        Scheduled(BackupJob job) {
            this.job = job;
        }

        void cancel() {
            ScheduledFuture<?> f = future;
            if (f != null) {
                f.cancel(false);
            }
        }
    }

    /** Human-readable preview of the next few fire times, for a settings screen. */
    public static java.util.List<ZonedDateTime> preview(Schedule schedule, int count) {
        java.util.List<ZonedDateTime> result = new java.util.ArrayList<>(count);
        ZonedDateTime cursor = ZonedDateTime.now();
        for (int i = 0; i < count; i++) {
            ZonedDateTime next = schedule.nextRun(cursor);
            if (next == null) {
                break;
            }
            result.add(next);
            cursor = next;
        }
        return result;
    }
}
