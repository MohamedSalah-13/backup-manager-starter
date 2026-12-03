package io.github.mohamedsalah13.backupmanager.notify;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.BackupListener;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tells someone when backups go wrong: a failed run, a run stored only in part, the first good
 * run after a bad one, and a job with no successful backup for too long.
 *
 * <pre>{@code
 * BackupNotifier notifier = BackupNotifier.builder(manager)
 *         .channel(new TelegramChannel(System.getenv("TELEGRAM_BOT_TOKEN"), "123456789"))
 *         .staleAfter(Duration.ofHours(26))      // a daily job that missed a day
 *         .build();
 * notifier.start();
 * ...
 * notifier.close();                            // before manager.close()
 * }</pre>
 *
 * <p>Nothing it does slows a backup down or fails it. The events only queue the notification;
 * it is worded and sent on a thread of the notifier's own, one at a time, and a channel that
 * fails is tried once more after {@link Builder#retryDelay a minute}, then logged.
 *
 * <p>"After a bad one" is judged from the catalog as the run starts: the run before it in the
 * job's history, so it holds across a restart. It has to be then, because a successful run ends
 * by applying retention, which drops failed runs older than the oldest backup it keeps.
 * Cancelled runs are passed over.
 *
 * <p>A job that never runs fires no event, so staleness is checked on a schedule of its own,
 * every {@link Builder#staleCheckInterval 15 minutes}, the first time one interval after
 * {@link #start()}: a run missed while the application was closed is caught up in that time
 * (see {@code Schedule.catchUpIfMissed}). A job with no successful backup at all counts from
 * when the notifier started. A stale job is reported once, and again only after it has had a
 * successful backup and gone stale anew, or after a restart. Disabled jobs are not checked.
 */
public final class BackupNotifier implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BackupNotifier.class);

    /** The events a notifier sends unless told otherwise. */
    public static final Set<NotificationEvent> DEFAULT_EVENTS = Set.copyOf(EnumSet.of(
            NotificationEvent.FAILED, NotificationEvent.PARTIAL, NotificationEvent.RECOVERED,
            NotificationEvent.STALE, NotificationEvent.RESTORE_TEST_FAILED));

    public static final Duration DEFAULT_STALE_CHECK_INTERVAL = Duration.ofMinutes(15);

    /** How long {@link #close()} waits for notifications still being sent. */
    static final Duration CLOSE_WAIT = Duration.ofSeconds(10);

    private static final Set<BackupStatus> NOT_AN_OUTCOME =
            EnumSet.of(BackupStatus.PENDING, BackupStatus.RUNNING, BackupStatus.CANCELLED);

    private static final AtomicInteger THREADS = new AtomicInteger();

    private final BackupManager manager;
    private final List<NotificationChannel> channels;
    private final Set<NotificationEvent> events;
    private final Duration staleAfter;
    private final Map<String, Duration> staleAfterByJob;
    private final Duration staleCheckInterval;
    private final Duration retryDelay;
    private final NotificationTexts texts;
    private final String origin;
    private final Clock clock;
    private final BackupListener listener = new Events();
    /** For each run in progress, whether the run before it failed or was stored only in part. */
    private final Map<String, Boolean> wentWrongBefore = new ConcurrentHashMap<>();
    /** For each job reported stale, the last success it was reported with; empty when it had none. */
    private final Map<String, Optional<Instant>> reportedStale = new ConcurrentHashMap<>();

    private volatile ScheduledThreadPoolExecutor executor;
    private volatile Instant watchingSince;

    private BackupNotifier(Builder b) {
        this.manager = b.manager;
        this.channels = List.copyOf(b.channels);
        this.events = Set.copyOf(b.events);
        this.staleAfter = b.staleAfter;
        this.staleAfterByJob = Map.copyOf(b.staleAfterByJob);
        this.staleCheckInterval = b.staleCheckInterval;
        this.retryDelay = b.retryDelay;
        NotificationTexts chosen = b.texts != null ? b.texts : NotificationTexts.forDefaultLocale();
        this.texts = b.zone != null ? chosen.withZone(b.zone) : chosen;
        this.origin = b.origin != null ? b.origin : machineName();
        this.clock = b.clock;
    }

    public static Builder builder(BackupManager manager) {
        return new Builder(manager);
    }

    /** Begins listening to the manager's runs and, when a limit is set, checking for staleness. */
    public synchronized void start() {
        if (executor != null) {
            return;
        }
        watchingSince = clock.instant();
        reportedStale.clear();
        ScheduledThreadPoolExecutor pool = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "backup-notifier-" + THREADS.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        // On close, what is queued now is still sent; retries waiting for their turn are not.
        pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        pool.setRemoveOnCancelPolicy(true);
        executor = pool;
        manager.addListener(listener);
        if (events.contains(NotificationEvent.STALE) && watchesStaleness()) {
            long every = staleCheckInterval.toMillis();
            pool.scheduleWithFixedDelay(this::checkStalenessQuietly, every, every, TimeUnit.MILLISECONDS);
        }
        log.info("Backup notifications on for {} through {}", events, channels.stream().map(NotificationChannel::name).toList());
    }

    public boolean isStarted() {
        return executor != null;
    }

    /**
     * Stops listening and checking, then waits up to ten seconds for the notifications already
     * queued, such as the failure of a backup made as the application closes.
     */
    @Override
    public synchronized void close() {
        ScheduledThreadPoolExecutor pool = executor;
        if (pool == null) {
            return;
        }
        manager.removeListener(listener);
        executor = null;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(CLOSE_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("Backup notifications still being sent after {}; leaving them", CLOSE_WAIT);
                pool.shutdownNow();
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Sends a test notification through every channel, on the calling thread, and says how each
     * went. Works whether or not the notifier is started.
     */
    public List<TestResult> sendTest() {
        Notification test = new Notification(NotificationEvent.TEST, null, null, null, clock.instant(), origin,
                texts.text("subject.TEST"), texts.text("text.TEST", origin));
        List<TestResult> results = new ArrayList<>();
        for (NotificationChannel channel : channels) {
            try {
                channel.send(test);
                results.add(new TestResult(channel.name(), null));
            } catch (IOException | RuntimeException e) {
                results.add(new TestResult(channel.name(), String.valueOf(e.getMessage())));
            }
        }
        return results;
    }

    public List<NotificationChannel> getChannels() {
        return channels;
    }

    public Set<NotificationEvent> getEvents() {
        return events;
    }

    /** How long a job may go without a successful backup, or empty when it is not checked. */
    public Optional<Duration> staleAfter(String jobName) {
        Duration limit = staleAfterByJob.containsKey(jobName) ? staleAfterByJob.get(jobName) : staleAfter;
        return limit == null || limit.isZero() || limit.isNegative() ? Optional.empty() : Optional.of(limit);
    }

    private boolean watchesStaleness() {
        return staleAfter != null || staleAfterByJob.values().stream().anyMatch(d -> d != null && !d.isZero());
    }

    // ------------------------------------------------------------------ events

    private final class Events implements BackupListener {

        /** Reads the run before this one now, on the run's thread, while retention has not pruned it. */
        @Override
        public void onStarted(String jobName, BackupRecord record) {
            if (!events.contains(NotificationEvent.RECOVERED)) {
                return;
            }
            try {
                wentWrongBefore.put(record.getId(), previousWentWrong(record));
            } catch (RuntimeException e) {
                log.debug("Could not read the run before {} of '{}': {}", record.getId(), jobName, e.toString());
            }
        }

        @Override
        public void onCompleted(BackupRecord record) {
            BackupRecord run = record.copy();
            Boolean before = wentWrongBefore.remove(run.getId());
            post(() -> completed(run, before));
        }

        @Override
        public void onFailed(BackupRecord record, Throwable error) {
            wentWrongBefore.remove(record.getId());
            BackupRecord run = record.copy();
            if (run.getErrorMessage() == null && error != null) {
                run.setErrorMessage(String.valueOf(error.getMessage()));
            }
            post(() -> failed(run));
        }

        @Override
        public void onCancelled(BackupRecord record) {
            wentWrongBefore.remove(record.getId());
        }

        @Override
        public void onRestoreTested(BackupRecord record, RestoreTest result) {
            if (!result.passed() && events.contains(NotificationEvent.RESTORE_TEST_FAILED)) {
                BackupRecord tested = record.copy();
                post(() -> deliver(restoreTestNotification(tested, result)));
            }
        }
    }

    private void post(Runnable work) {
        ScheduledThreadPoolExecutor pool = executor;
        if (pool == null) {
            return;
        }
        try {
            pool.execute(() -> {
                try {
                    work.run();
                } catch (RuntimeException e) {
                    log.warn("Could not prepare a backup notification: {}", e.toString(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            log.debug("Backup notifier closed; not notifying");
        }
    }

    /** Waits until everything queued so far has been handled; retries waiting their turn are not. */
    void awaitQueued() throws Exception {
        ScheduledThreadPoolExecutor pool = executor;
        if (pool != null) {
            pool.submit(() -> { }).get(30, TimeUnit.SECONDS);
        }
    }

    /**
     * @param before whether the run before went wrong, as read when this run started; null when
     *               the notifier was not listening then, and the catalog is read now instead
     */
    private void completed(BackupRecord run, Boolean before) {
        reportedStale.remove(run.getJobName());
        if (run.getStatus() == BackupStatus.PARTIAL) {
            if (events.contains(NotificationEvent.PARTIAL)) {
                deliver(runNotification(NotificationEvent.PARTIAL, run));
            }
            return;
        }
        if (run.getStatus() == BackupStatus.SUCCESS && events.contains(NotificationEvent.RECOVERED)
                && (before != null ? before : previousWentWrong(run))) {
            deliver(runNotification(NotificationEvent.RECOVERED, run));
        }
    }

    private void failed(BackupRecord run) {
        if (events.contains(NotificationEvent.FAILED)) {
            deliver(runNotification(NotificationEvent.FAILED, run));
        }
    }

    /** True when the run before this one in the catalog failed or was stored only in part. */
    private boolean previousWentWrong(BackupRecord run) {
        return manager.history(run.getJobName()).stream()
                .filter(r -> !r.getId().equals(run.getId()))
                .filter(r -> r.getStartedAt().isBefore(run.getStartedAt()))
                .filter(r -> !NOT_AN_OUTCOME.contains(r.getStatus()))
                .max(Comparator.comparing(BackupRecord::getStartedAt))
                .map(r -> r.getStatus() == BackupStatus.FAILED || r.getStatus() == BackupStatus.PARTIAL)
                .orElse(false);
    }

    private Notification runNotification(NotificationEvent event, BackupRecord run) {
        Instant at = run.getFinishedAt() != null ? run.getFinishedAt() : run.getStartedAt();
        StringBuilder text = new StringBuilder(texts.text("text." + event.name(),
                run.getJobName(), origin, texts.dateTime(at)));
        if (event == NotificationEvent.PARTIAL) {
            for (StoredLocation location : run.getLocations()) {
                if (!location.isAvailable()) {
                    text.append('\n').append(texts.text("text.notStoredOn", location.getProviderName(),
                            String.valueOf(location.getFailureMessage())));
                }
            }
        }
        if (event != NotificationEvent.RECOVERED && run.getErrorMessage() != null
                && !(event == NotificationEvent.PARTIAL && text.indexOf("\n") >= 0)) {
            text.append('\n').append(texts.text("text.error", run.getErrorMessage()));
        }
        return new Notification(event, run.getJobName(), run, null, clock.instant(), origin,
                texts.text("subject." + event.name(), run.getJobName()), text.toString());
    }

    private Notification restoreTestNotification(BackupRecord tested, RestoreTest result) {
        String text = texts.text("text.RESTORE_TEST_FAILED", tested.getJobName(), origin,
                texts.dateTime(tested.getStartedAt()), texts.dateTime(result.testedAt()))
                + '\n' + texts.text("text.error", String.valueOf(result.error()));
        return new Notification(NotificationEvent.RESTORE_TEST_FAILED, tested.getJobName(), tested, null,
                clock.instant(), origin, texts.text("subject.RESTORE_TEST_FAILED", tested.getJobName()), text);
    }

    // --------------------------------------------------------------- staleness

    private void checkStalenessQuietly() {
        try {
            checkStaleness();
        } catch (RuntimeException e) {
            log.warn("Could not check whether the backups are recent: {}", e.toString(), e);
        }
    }

    /** Reports every enabled job whose last successful backup is older than its limit. */
    void checkStaleness() {
        Instant now = clock.instant();
        Instant since = watchingSince != null ? watchingSince : now;
        for (BackupJob job : manager.getJobs()) {
            String name = job.getName();
            Optional<Duration> limit = staleAfter(name);
            if (!job.isEnabled() || limit.isEmpty()) {
                continue;
            }
            Optional<Instant> last = manager.latest(name).map(BackupRecord::getStartedAt);
            Instant reference = last.orElse(since);
            Duration age = Duration.between(reference, now);
            if (age.compareTo(limit.get()) <= 0) {
                reportedStale.remove(name);
                continue;
            }
            if (last.equals(reportedStale.get(name))) {
                continue;
            }
            reportedStale.put(name, last);
            String text = last.isPresent()
                    ? texts.text("text.STALE", name, origin, texts.dateTime(reference), texts.duration(age))
                    : texts.text("text.STALE.never", name, origin, texts.dateTime(reference), texts.duration(age));
            deliver(new Notification(NotificationEvent.STALE, name, null, last.orElse(null), now, origin,
                    texts.text("subject.STALE", name), text));
        }
    }

    // ---------------------------------------------------------------- delivery

    private void deliver(Notification notification) {
        for (NotificationChannel channel : channels) {
            attempt(channel, notification, true);
        }
    }

    private void attempt(NotificationChannel channel, Notification notification, boolean firstTry) {
        try {
            channel.send(notification);
            log.debug("Sent the {} notification of '{}' through {}", notification.event(), notification.jobName(),
                    channel.name());
        } catch (IOException | RuntimeException e) {
            ScheduledThreadPoolExecutor pool = executor;
            if (firstTry && pool != null) {
                log.warn("Could not send the {} notification of '{}' through {}; trying again in {}: {}",
                        notification.event(), notification.jobName(), channel.name(), retryDelay, e.getMessage());
                try {
                    pool.schedule(() -> attempt(channel, notification, false),
                            retryDelay.toMillis(), TimeUnit.MILLISECONDS);
                    return;
                } catch (RejectedExecutionException closed) {
                    // Closing: no second try.
                }
            }
            log.error("Could not send the {} notification of '{}' through {}: {}",
                    notification.event(), notification.jobName(), channel.name(), e.getMessage());
        }
    }

    private static String machineName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException | RuntimeException e) {
            return "localhost";
        }
    }

    @Override
    public String toString() {
        return "BackupNotifier[" + channels.stream().map(NotificationChannel::name).toList() + ", " + events + "]";
    }

    /** How a test notification went through one channel. */
    public record TestResult(String channel, String error) {

        public boolean delivered() {
            return error == null;
        }
    }

    public static final class Builder {

        private final BackupManager manager;
        private final List<NotificationChannel> channels = new ArrayList<>();
        private Set<NotificationEvent> events = DEFAULT_EVENTS;
        private Duration staleAfter;
        private final Map<String, Duration> staleAfterByJob = new LinkedHashMap<>();
        private Duration staleCheckInterval = DEFAULT_STALE_CHECK_INTERVAL;
        private Duration retryDelay = Duration.ofMinutes(1);
        private NotificationTexts texts;
        private ZoneId zone;
        private String origin;
        private Clock clock = Clock.systemUTC();

        private Builder(BackupManager manager) {
            this.manager = Objects.requireNonNull(manager, "manager");
        }

        public Builder channel(NotificationChannel channel) {
            channels.add(Objects.requireNonNull(channel, "channel"));
            return this;
        }

        public Builder channels(List<? extends NotificationChannel> list) {
            list.forEach(this::channel);
            return this;
        }

        /**
         * Which events to send; by default {@link #DEFAULT_EVENTS}: failed, partial, recovered,
         * stale and a failed restore test. {@link NotificationEvent#TEST} is only ever sent by {@link #sendTest()}.
         */
        public Builder events(NotificationEvent... chosen) {
            return events(new java.util.HashSet<>(java.util.Arrays.asList(chosen)));
        }

        public Builder events(Set<NotificationEvent> chosen) {
            EnumSet<NotificationEvent> set = EnumSet.noneOf(NotificationEvent.class);
            set.addAll(chosen);
            set.remove(NotificationEvent.TEST);
            this.events = set;
            return this;
        }

        /**
         * How long any enabled job may go without a successful backup before it is reported. Off
         * unless set. Give it some room past the job's schedule: a day and two hours for a daily
         * job, so a slow night is not reported.
         */
        public Builder staleAfter(Duration limit) {
            this.staleAfter = limit;
            return this;
        }

        /** The limit for one job, in place of {@link #staleAfter(Duration)}; zero leaves the job out. */
        public Builder staleAfter(String jobName, Duration limit) {
            staleAfterByJob.put(Objects.requireNonNull(jobName, "jobName"), limit == null ? Duration.ZERO : limit);
            return this;
        }

        /** How often staleness is checked; 15 minutes by default. */
        public Builder staleCheckInterval(Duration interval) {
            if (interval == null || interval.isZero() || interval.isNegative()) {
                throw new IllegalArgumentException("The interval between staleness checks must be positive");
            }
            this.staleCheckInterval = interval;
            return this;
        }

        /** How long to wait before the second and last try of a channel that failed; a minute by default. */
        public Builder retryDelay(Duration delay) {
            if (delay == null || delay.isNegative()) {
                throw new IllegalArgumentException("The retry delay cannot be negative");
            }
            this.retryDelay = delay;
            return this;
        }

        /** The words of the notifications; by default those of the machine's language. */
        public Builder texts(NotificationTexts texts) {
            this.texts = texts;
            return this;
        }

        /** Shorthand for {@code texts(NotificationTexts.forLocale(locale))}. */
        public Builder locale(Locale locale) {
            return texts(NotificationTexts.forLocale(locale));
        }

        /** The time zone the dates are shown in; the machine's by default. */
        public Builder zone(ZoneId zone) {
            this.zone = zone;
            return this;
        }

        /** Names the machine or site in every notification; its host name by default. */
        public Builder origin(String origin) {
            this.origin = origin == null || origin.isBlank() ? null : origin.strip();
            return this;
        }

        /** Overrides the clock, for tests of staleness. */
        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        public BackupNotifier build() {
            if (channels.isEmpty()) {
                throw new IllegalArgumentException("A notifier needs at least one channel to send through");
            }
            return new BackupNotifier(this);
        }
    }
}
