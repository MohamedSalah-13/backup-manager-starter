package io.github.mohamedsalah13.backupmanager.core.model;

import io.github.mohamedsalah13.backupmanager.core.api.BackupSource;
import io.github.mohamedsalah13.backupmanager.core.api.Compressor;
import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.api.RetentionPolicy;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.compress.GzipCompressor;
import io.github.mohamedsalah13.backupmanager.core.compress.NoCompression;
import io.github.mohamedsalah13.backupmanager.core.crypto.AesGcmEncryptor;
import io.github.mohamedsalah13.backupmanager.core.crypto.NoEncryption;
import io.github.mohamedsalah13.backupmanager.core.retention.RetentionPolicies;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One backup task: what to capture, how to package it, where to put it, how long to keep
 * it and when to run it.
 *
 * <p>Build with {@link #builder(String)}. The source and every destination are held for
 * the job's lifetime and reused across runs, so they must be safe to use repeatedly and
 * from a scheduler thread.
 */
public final class BackupJob {

    private final String name;
    private final String description;
    private final BackupSource source;
    private final List<StorageProvider> destinations;
    private final Compressor compressor;
    private final Encryptor encryptor;
    private final RetentionPolicy retention;
    private final Schedule schedule;
    private final BackupType defaultType;
    private final int fullEvery;
    private final String pathPrefix;
    private final boolean verifyAfterStore;
    private final boolean enabled;
    private final Duration timeout;
    private final int maxRetries;
    private final Duration retryDelay;
    private final boolean requireAllDestinations;
    private final Duration shutdownBackupWait;
    private final Schedule restoreTestSchedule;
    private final RestoreTest.Method restoreTestMethod;

    private BackupJob(Builder b) {
        this.name = b.name;
        this.description = b.description;
        this.source = b.source;
        this.destinations = List.copyOf(b.destinations);
        this.compressor = b.compressor;
        this.encryptor = b.encryptor;
        this.retention = b.retention;
        this.schedule = b.schedule;
        this.restoreTestSchedule = b.restoreTestSchedule;
        this.restoreTestMethod = b.restoreTestMethod;
        this.defaultType = b.defaultType;
        this.fullEvery = b.fullEvery;
        this.pathPrefix = b.pathPrefix;
        this.verifyAfterStore = b.verifyAfterStore;
        this.enabled = b.enabled;
        this.timeout = b.timeout;
        this.maxRetries = b.maxRetries;
        this.retryDelay = b.retryDelay;
        this.requireAllDestinations = b.requireAllDestinations;
        this.shutdownBackupWait = b.shutdownBackupWait;
    }

    public static Builder builder(String name) {
        return new Builder(name);
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public BackupSource getSource() {
        return source;
    }

    public List<StorageProvider> getDestinations() {
        return destinations;
    }

    public Compressor getCompressor() {
        return compressor;
    }

    public Encryptor getEncryptor() {
        return encryptor;
    }

    public RetentionPolicy getRetention() {
        return retention;
    }

    public Schedule getSchedule() {
        return schedule;
    }

    public BackupType getDefaultType() {
        return defaultType;
    }

    /**
     * How often an incremental or differential job takes a full backup instead: every
     * {@code n}-th run. Zero means never, which leaves one chain growing for ever.
     */
    public int getFullEvery() {
        return fullEvery;
    }

    /** Folder inside each destination that this job's artifacts go into. */
    public String getPathPrefix() {
        return pathPrefix;
    }

    /** Whether to re-read each stored copy and compare checksums after uploading. */
    public boolean isVerifyAfterStore() {
        return verifyAfterStore;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public int getMaxRetries() {
        return maxRetries;
    }

    public Duration getRetryDelay() {
        return retryDelay;
    }

    /** When true, a single failed destination fails the whole run instead of marking it partial. */
    public boolean isRequireAllDestinations() {
        return requireAllDestinations;
    }

    /** True when the job is backed up as the application closes; see {@link Builder#backupOnShutdown}. */
    public boolean isBackupOnShutdown() {
        return shutdownBackupWait != null;
    }

    /** When the job's latest backup is tested to see that it restores; manual, the default, for never on its own. */
    public Schedule getRestoreTestSchedule() {
        return restoreTestSchedule;
    }

    /** How far a test of this job's backups goes; see {@link Builder#restoreTest(Schedule, RestoreTest.Method)}. */
    public RestoreTest.Method getRestoreTestMethod() {
        return restoreTestMethod;
    }

    /** The longest the application waits for this job's backup as it closes, or {@code null} for none. */
    public Duration getShutdownBackupWait() {
        return shutdownBackupWait;
    }

    @Override
    public String toString() {
        return "BackupJob[" + name + " " + source.type() + " -> "
                + destinations.stream().map(StorageProvider::name).toList() + " " + schedule + "]";
    }

    public static final class Builder {

        private final String name;
        private String description;
        private BackupSource source;
        private final List<StorageProvider> destinations = new ArrayList<>();
        private Compressor compressor = new GzipCompressor();
        private Encryptor encryptor = NoEncryption.INSTANCE;
        private RetentionPolicy retention = RetentionPolicies.keepLast(10);
        private Schedule schedule = Schedule.manual();
        private BackupType defaultType = BackupType.FULL;
        private int fullEvery;
        private String pathPrefix;
        private boolean verifyAfterStore = true;
        private boolean enabled = true;
        private Duration timeout = Duration.ofHours(6);
        private int maxRetries = 2;
        private Duration retryDelay = Duration.ofSeconds(30);
        private boolean requireAllDestinations;
        private Duration shutdownBackupWait;
        private Schedule restoreTestSchedule = Schedule.manual();
        private RestoreTest.Method restoreTestMethod = RestoreTest.Method.READ;

        private Builder(String name) {
            if (name == null || name.isBlank()) {
                throw new BackupException.Configuration("Job name must not be blank");
            }
            this.name = name.trim();
            this.pathPrefix = this.name;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder source(BackupSource source) {
            this.source = source;
            return this;
        }

        /** Adds a destination. Artifacts are copied to every destination on every run. */
        public Builder destination(StorageProvider provider) {
            this.destinations.add(provider);
            return this;
        }

        public Builder destinations(List<StorageProvider> providers) {
            this.destinations.addAll(providers);
            return this;
        }

        public Builder compressor(Compressor compressor) {
            this.compressor = compressor != null ? compressor : NoCompression.INSTANCE;
            return this;
        }

        public Builder noCompression() {
            this.compressor = NoCompression.INSTANCE;
            return this;
        }

        public Builder encryptor(Encryptor encryptor) {
            this.encryptor = encryptor != null ? encryptor : NoEncryption.INSTANCE;
            return this;
        }

        /**
         * Encrypts with AES-256-GCM. Store the password somewhere safe and separate from
         * the backups: without it the artifacts are unrecoverable by design.
         */
        public Builder encryptWithPassword(String password) {
            this.encryptor = AesGcmEncryptor.withPassword(password);
            return this;
        }

        public Builder retention(RetentionPolicy retention) {
            this.retention = retention != null ? retention : RetentionPolicy.KEEP_ALL;
            return this;
        }

        public Builder retention(RetentionRule rule) {
            this.retention = RetentionPolicies.of(rule);
            return this;
        }

        public Builder schedule(Schedule schedule) {
            this.schedule = schedule != null ? schedule : Schedule.manual();
            return this;
        }

        public Builder cron(String expression) {
            this.schedule = Schedule.cron(expression);
            return this;
        }

        public Builder dailyAt(int hour, int minute) {
            this.schedule = Schedule.dailyAt(hour, minute);
            return this;
        }

        public Builder defaultType(BackupType type) {
            this.defaultType = type != null ? type : BackupType.FULL;
            return this;
        }

        /**
         * Makes every {@code runs}-th backup a full one, so an incremental or differential
         * chain ends and retention can prune the chain before it. With {@code fullEvery(7)}
         * a daily incremental job takes one full backup a week.
         *
         * <p>Without it the job keeps extending a single chain: every backup stays
         * restorable, but nothing in the chain can ever be deleted. Zero, the default,
         * turns the limit off; it has no effect on a job whose backups are all full.
         */
        public Builder fullEvery(int runs) {
            this.fullEvery = Math.max(0, runs);
            return this;
        }

        public Builder pathPrefix(String prefix) {
            this.pathPrefix = prefix;
            return this;
        }

        public Builder verifyAfterStore(boolean verify) {
            this.verifyAfterStore = verify;
            return this;
        }

        public Builder enabled(boolean enabled) {
            this.enabled = enabled;
            return this;
        }

        /**
         * The longest a run may take, retries and the waits between them included. A run still
         * going at the deadline is stopped and recorded as failed. Default six hours; null or
         * zero for no limit.
         */
        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /**
         * How many times a failed step is tried again, each on its own: the dump, and each
         * destination's upload. A destination that refuses the artifact is offered the same
         * staged file again rather than causing a new dump. Default 2.
         */
        public Builder maxRetries(int maxRetries) {
            this.maxRetries = Math.max(0, maxRetries);
            return this;
        }

        public Builder retryDelay(Duration delay) {
            this.retryDelay = delay;
            return this;
        }

        public Builder requireAllDestinations(boolean require) {
            this.requireAllDestinations = require;
            return this;
        }

        /**
         * Backs the job up as the application closes, waiting at most {@code maxWait} for it.
         *
         * <p>This marks the job; the backup itself happens when the application calls
         * {@code BackupManager.backupOnShutdown()} on its way out. The Spring Boot starter does
         * that when the context closes. A backup still running at {@code maxWait} is stopped and
         * recorded as failed.
         *
         * @param maxWait how long closing may wait for this job; null for no backup at shutdown
         */
        public Builder backupOnShutdown(Duration maxWait) {
            if (maxWait != null && (maxWait.isZero() || maxWait.isNegative())) {
                throw new BackupException.Configuration(
                        "Job '" + name + "': the wait for a backup at shutdown must be positive but was " + maxWait);
            }
            this.shutdownBackupWait = maxWait;
            return this;
        }

        /** As {@link #restoreTest(Schedule, RestoreTest.Method)}, reading the backup through. */
        public Builder restoreTest(Schedule schedule) {
            return restoreTest(schedule, RestoreTest.Method.READ);
        }

        /**
         * Tests on a schedule of its own that the job's latest backup restores, and keeps the
         * result on that backup's record. A backup nobody has read is a hypothesis, not a
         * safety net.
         *
         * <p>{@link RestoreTest.Method#READ} downloads the backup, checks its checksum, decrypts
         * it and reads it through. {@link RestoreTest.Method#SCRATCH} goes further where the
         * source allows: it restores into a temporary database beside the real one, which the
         * account must be allowed to create and drop, then drops it.
         *
         * <p>A test changes none of the data the job backs up, and does not stop the job from
         * backing up while it runs. {@code BackupManager.testLatestRestore} runs the same test
         * on request.
         *
         * @param schedule when to test, such as {@code Schedule.cron("0 0 4 * * SUN")}; a
         *                 manual schedule for never
         */
        public Builder restoreTest(Schedule schedule, RestoreTest.Method method) {
            this.restoreTestSchedule = Objects.requireNonNull(schedule, "schedule");
            this.restoreTestMethod = Objects.requireNonNull(method, "method");
            return this;
        }

        public BackupJob build() {
            Objects.requireNonNull(source, "A backup job needs a source; call source(...)");
            if (destinations.isEmpty()) {
                throw new BackupException.Configuration(
                        "Job '" + name + "' has no destination; call destination(...) at least once");
            }
            if (!source.supportedTypes().contains(defaultType)) {
                throw new BackupException.Configuration(
                        "Source " + source.type() + " does not support " + defaultType
                                + " backups; it supports " + source.supportedTypes());
            }
            return new BackupJob(this);
        }
    }
}
