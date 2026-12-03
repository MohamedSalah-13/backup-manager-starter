package io.github.mohamedsalah13.backupmanager.core.engine;

import io.github.mohamedsalah13.backupmanager.core.api.BackupContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Watches one backup run from another thread: ends it when it overruns the job's timeout, and
 * makes a cancellation reach a source that is blocked and not looking at the flag.
 *
 * <p>Stopping a run takes three steps, each stronger than the last:
 * <ol>
 *   <li>The cancel flag is set. Sources check it between units of work.</li>
 *   <li>The source's {@linkplain BackupContext#onCancel cancel actions} run at once, from this
 *       thread: they close the connection or kill the process the source is blocked on.</li>
 *   <li>If the run is still inside the source, an upload or a verification
 *       {@value #GRACE_SECONDS} seconds later, its thread is interrupted. Only there: an
 *       interrupt that landed while the catalog was being written could break the write.</li>
 * </ol>
 */
final class RunWatchdog implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RunWatchdog.class);

    static final long GRACE_SECONDS = 5;
    private static final long POLL_MILLIS = 100;

    /** One thread for every run in the process; each poll is a handful of field reads. */
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "backup-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final String jobName;
    private final Duration timeout;
    /** True when the limit is one the caller set for this run, not the job's timeout. */
    private final boolean ownLimit;
    private final AtomicBoolean cancelled;
    private final Thread worker;
    private final long deadline;

    private final Object lock = new Object();
    private boolean guarded;
    private boolean interruptSent;

    private volatile boolean timedOut;
    private volatile long stopRequestedAt;
    private volatile BackupContext context;
    private volatile ScheduledFuture<?> poller;

    private RunWatchdog(String jobName, Duration timeout, boolean ownLimit, AtomicBoolean cancelled,
                        Thread worker) {
        this.jobName = jobName;
        this.timeout = isLimit(timeout) ? timeout : null;
        this.ownLimit = ownLimit;
        this.cancelled = cancelled;
        this.worker = worker;
        this.deadline = this.timeout != null ? System.nanoTime() + saturatedNanos(this.timeout) : 0L;
    }

    /** Starts watching a run that executes on {@code worker}. A null or zero timeout means none. */
    static RunWatchdog start(String jobName, Duration timeout, AtomicBoolean cancelled, Thread worker) {
        return start(jobName, timeout, null, cancelled, worker);
    }

    /**
     * As {@link #start(String, Duration, AtomicBoolean, Thread)}, with a limit of the run's own
     * on top of the job's timeout. The shorter one applies; null or zero means none.
     */
    static RunWatchdog start(String jobName, Duration jobTimeout, Duration runLimit,
                             AtomicBoolean cancelled, Thread worker) {
        boolean ownLimit = isLimit(runLimit)
                && (!isLimit(jobTimeout) || runLimit.compareTo(jobTimeout) < 0);
        RunWatchdog watchdog = new RunWatchdog(
                jobName, ownLimit ? runLimit : jobTimeout, ownLimit, cancelled, worker);
        watchdog.poller = TIMER.scheduleWithFixedDelay(
                watchdog::poll, POLL_MILLIS, POLL_MILLIS, TimeUnit.MILLISECONDS);
        return watchdog;
    }

    private void poll() {
        try {
            long now = System.nanoTime();
            if (timeout != null && !timedOut && now - deadline >= 0) {
                timedOut = true;
                cancelled.set(true);
                if (ownLimit) {
                    log.warn("Job '{}' has run longer than the {} it was given; stopping it",
                            jobName, describe(timeout));
                } else {
                    log.warn("Job '{}' has run longer than its timeout of {}; stopping it",
                            jobName, describe(timeout));
                }
            }
            if (!cancelled.get()) {
                return;
            }
            if (stopRequestedAt == 0L) {
                stopRequestedAt = now;
            }
            BackupContext ctx = context;
            if (ctx != null) {
                ctx.fireCancelActions();
            }
            if (now - stopRequestedAt >= TimeUnit.SECONDS.toNanos(GRACE_SECONDS)) {
                interruptIfGuarded();
            }
        } catch (RuntimeException e) {
            // A failing poll must not cancel the scheduled task, or the run loses its watchdog.
            log.debug("Watchdog poll for job '{}' failed: {}", jobName, e.toString());
        }
    }

    private void interruptIfGuarded() {
        synchronized (lock) {
            if (guarded && !interruptSent) {
                interruptSent = true;
                log.warn("Job '{}' has not stopped {}s after it was asked to; interrupting it",
                        jobName, GRACE_SECONDS);
                worker.interrupt();
            }
        }
    }

    /** The source whose cancel actions to run once the run is stopped; null when none is dumping. */
    void watch(BackupContext ctx) {
        this.context = ctx;
        if (ctx != null && cancelled.get()) {
            ctx.fireCancelActions();
        }
    }

    /** Marks the start of a stretch of work that may be interrupted if it will not stop. */
    void enterGuarded() {
        synchronized (lock) {
            guarded = true;
        }
    }

    /**
     * Marks its end. An interrupt this watchdog sent is cleared here, so it cannot outlive the
     * run on a pooled thread and break whatever that thread does next.
     */
    void exitGuarded() {
        boolean ours;
        synchronized (lock) {
            guarded = false;
            ours = interruptSent;
            interruptSent = false;
        }
        if (ours && Thread.currentThread() == worker) {
            Thread.interrupted();
        }
    }

    /** True when it was the timeout, not a request, that stopped the run. */
    boolean timedOut() {
        return timedOut;
    }

    String timeoutMessage() {
        return "Timed out after " + describe(timeout) + ": the run took longer than "
                + (ownLimit ? "the time it was given" : "the job's timeout");
    }

    private static boolean isLimit(Duration duration) {
        return duration != null && !duration.isNegative() && !duration.isZero();
    }

    /**
     * Stops watching. Called once every copy is stored and verified: what is left is short, and
     * failing a run whose copies are already safe would only leave them unrecorded.
     */
    void disarm() {
        ScheduledFuture<?> task = poller;
        if (task != null) {
            task.cancel(false);
        }
    }

    @Override
    public void close() {
        disarm();
        exitGuarded();
        context = null;
    }

    static String describe(Duration duration) {
        if (duration == null) {
            return "no limit";
        }
        long seconds = duration.getSeconds();
        if (seconds == 0) {
            return duration.toMillis() + "ms";
        }
        StringBuilder text = new StringBuilder();
        long hours = seconds / 3600;
        long minutes = seconds % 3600 / 60;
        long rest = seconds % 60;
        if (hours > 0) {
            text.append(hours).append('h');
        }
        if (minutes > 0) {
            text.append(text.isEmpty() ? "" : " ").append(minutes).append('m');
        }
        if (rest > 0 || text.isEmpty()) {
            text.append(text.isEmpty() ? "" : " ").append(rest).append('s');
        }
        return text.toString();
    }

    private static long saturatedNanos(Duration duration) {
        try {
            return duration.toNanos();
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE / 2;
        }
    }
}
