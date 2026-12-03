package io.github.mohamedsalah13.backupmanager.core.model;

import io.github.mohamedsalah13.backupmanager.core.schedule.CronExpression;

import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * When a job should run. A schedule is either cron-driven, a fixed interval, or manual
 * (triggered only by an explicit call).
 *
 * <p>A schedule is immutable: {@link #catchUpIfMissed(boolean)} returns a new one.
 */
public final class Schedule {

    public enum Kind {
        MANUAL, CRON, FIXED_INTERVAL
    }

    /** How long after the scheduler starts a missed run is made up, unless told otherwise. */
    public static final Duration DEFAULT_CATCH_UP_DELAY = Duration.ofMinutes(1);

    private final Kind kind;
    private final String cron;
    private final Duration interval;
    private final Duration initialDelay;
    private final ZoneId zone;
    /** Null when a missed run is not made up. */
    private final Duration catchUpDelay;

    private transient CronExpression parsedCron;

    private Schedule(Kind kind, String cron, Duration interval, Duration initialDelay, ZoneId zone) {
        this(kind, cron, interval, initialDelay, zone, null);
    }

    private Schedule(Kind kind, String cron, Duration interval, Duration initialDelay, ZoneId zone,
                     Duration catchUpDelay) {
        this.kind = kind;
        this.cron = cron;
        this.interval = interval;
        this.initialDelay = initialDelay;
        this.zone = zone != null ? zone : ZoneId.systemDefault();
        this.catchUpDelay = catchUpDelay;
    }

    /** Never fires on its own; run it with an explicit trigger. */
    public static Schedule manual() {
        return new Schedule(Kind.MANUAL, null, null, null, null);
    }

    /** Cron in the system default zone. */
    public static Schedule cron(String expression) {
        return cron(expression, ZoneId.systemDefault());
    }

    /**
     * Cron in an explicit zone. Pin the zone when backups must line up with a business
     * calendar rather than the server's locale.
     */
    public static Schedule cron(String expression, ZoneId zone) {
        CronExpression parsed = CronExpression.parse(expression);
        Schedule s = new Schedule(Kind.CRON, expression, null, null, zone);
        s.parsedCron = parsed;
        return s;
    }

    public static Schedule every(Duration interval) {
        return every(interval, interval);
    }

    public static Schedule every(Duration interval, Duration initialDelay) {
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new BackupException.Configuration("Schedule interval must be positive but was " + interval);
        }
        return new Schedule(Kind.FIXED_INTERVAL, null, interval,
                initialDelay != null ? initialDelay : interval, null);
    }

    /** Convenience shorthands for the schedules desktop apps ask for most. */
    public static Schedule dailyAt(int hour, int minute) {
        return cron("0 " + minute + " " + hour + " * * *");
    }

    public static Schedule hourly() {
        return cron("0 0 * * * *");
    }

    public static Schedule weeklyOn(java.time.DayOfWeek day, int hour, int minute) {
        return cron("0 " + minute + " " + hour + " ? * " + (day.getValue() % 7));
    }

    /** Next fire time after {@code from}, or {@code null} for manual schedules. */
    public ZonedDateTime nextRun(ZonedDateTime from) {
        return switch (kind) {
            case MANUAL -> null;
            case CRON -> cronExpression().next(from.withZoneSameInstant(zone));
            case FIXED_INTERVAL -> from.plus(interval);
        };
    }

    /** Delay before the very first run of a fixed-interval schedule. */
    public Duration firstDelay() {
        return kind == Kind.FIXED_INTERVAL ? initialDelay : Duration.ZERO;
    }

    /**
     * Makes up a run missed while the application was not running, {@link #DEFAULT_CATCH_UP_DELAY}
     * after the scheduler starts.
     *
     * <p>A desktop application is usually closed at night, so a job set for {@code dailyAt(2, 30)}
     * would otherwise never run. With this, when the scheduler starts and the job's last
     * successful backup is older than the last time the schedule was due, the job runs shortly
     * after start instead of waiting for the next due time. A job that has never backed up
     * successfully counts as having missed its run. For a fixed interval, "due" means the
     * interval has passed since the last successful backup.
     *
     * <p>The catch-up never adds a run when the schedule is about to fire anyway: the earlier of
     * the two is booked, and the schedule carries on from there as usual.
     *
     * @param catchUp false to turn catching up back off
     * @throws BackupException.Configuration on a manual schedule, which has no runs to miss
     */
    public Schedule catchUpIfMissed(boolean catchUp) {
        return catchUp ? catchUpIfMissed(DEFAULT_CATCH_UP_DELAY) : withCatchUpDelay(null);
    }

    /**
     * As {@link #catchUpIfMissed(boolean)}, making up the missed run {@code delay} after the
     * scheduler starts. Leave the application a moment to start first: a delay of zero runs the
     * backup while it is still starting up.
     */
    public Schedule catchUpIfMissed(Duration delay) {
        if (delay == null || delay.isNegative()) {
            throw new BackupException.Configuration(
                    "The catch-up delay must be zero or more but was " + delay);
        }
        if (kind == Kind.MANUAL) {
            throw new BackupException.Configuration(
                    "A manual schedule never runs on its own, so it has no missed run to catch up");
        }
        return withCatchUpDelay(delay);
    }

    private Schedule withCatchUpDelay(Duration delay) {
        Schedule copy = new Schedule(kind, cron, interval, initialDelay, zone, delay);
        copy.parsedCron = parsedCron;
        return copy;
    }

    /** True when a run missed while the application was down is made up at start. */
    public boolean isCatchUpIfMissed() {
        return catchUpDelay != null;
    }

    /** How long after start a missed run is made up, or {@code null} when it is not. */
    public Duration getCatchUpDelay() {
        return catchUpDelay;
    }

    private CronExpression cronExpression() {
        CronExpression local = parsedCron;
        if (local == null) {
            local = CronExpression.parse(cron);
            parsedCron = local;
        }
        return local;
    }

    public Kind getKind() {
        return kind;
    }

    public String getCron() {
        return cron;
    }

    public Duration getInterval() {
        return interval;
    }

    public ZoneId getZone() {
        return zone;
    }

    public boolean isAutomatic() {
        return kind != Kind.MANUAL;
    }

    @Override
    public String toString() {
        String text = switch (kind) {
            case MANUAL -> "manual";
            case CRON -> "cron(" + cron + " @" + zone + ")";
            case FIXED_INTERVAL -> "every " + interval;
        };
        return catchUpDelay != null ? text + ", catching up a missed run" : text;
    }
}
