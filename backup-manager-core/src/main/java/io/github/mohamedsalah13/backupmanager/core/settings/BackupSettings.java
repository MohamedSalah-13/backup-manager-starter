package io.github.mohamedsalah13.backupmanager.core.settings;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.api.RetentionPolicy;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.crypto.AesGcmEncryptor;
import io.github.mohamedsalah13.backupmanager.core.crypto.NoEncryption;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.RetentionRule;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.retention.RetentionPolicies;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A job's settings as a user chooses them: where its backups go, whether they are encrypted, how
 * long they are kept and when it runs. Everything about a job but its source, which stays in the
 * application's code. Saved as JSON wherever the application likes, and made into a job with
 * {@link #applyTo}:
 *
 * <pre>{@code
 * SecretStore secrets = new FileSecretStore(appFolder.resolve("secrets.json"));
 * BackupSettings settings = Files.exists(file) ? BackupSettings.read(file)
 *         : BackupSettings.create().withDestinations(List.of(
 *                 BackupSettings.Destination.local("local", defaultFolder)));
 *
 * BackupJob job = settings.applyTo(BackupJob.builder("customers").source(source), secrets).build();
 * }</pre>
 *
 * <p><strong>No secret is ever in the settings file.</strong> The encryption password and a
 * destination's {@link DestinationType.Kind#SECRET} fields live in a {@link SecretStore}, under
 * keys made from this settings' {@link #getId() id} and the destination's, so the file can be
 * copied, shared or backed up as it is. A password that is replaced is kept
 * ({@link #changePassword}), and the job decrypts with any of them, so the backups made before
 * the change still restore. For the same reason turning encryption off keeps the passwords:
 * {@link #createEncryptor} then writes new backups in the clear and still opens the old ones.
 *
 * <p>Destinations are named by {@link DestinationType} id, so the file never names a class from a
 * module that may be missing. One whose module is missing fails {@link #applyTo} with a message
 * that names the module to add.
 *
 * <p>Instances are immutable; the {@code with} methods return a changed copy.
 */
public final class BackupSettings {

    /** Bumped only when a reader of the previous version could misread the file. */
    public static final int FORMAT_VERSION = 1;

    /** How far {@link #earlierPasswords} looks: far beyond any real history, short of a loop. */
    private static final int MAX_EARLIER_PASSWORDS = 1000;

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
            .enable(SerializationFeature.INDENT_OUTPUT)
            // A file written by a newer build that added fields still reads.
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    private final String id;
    private final List<Destination> destinations;
    private final boolean encrypted;
    private final RetentionRule retention;
    private final Schedule schedule;

    private BackupSettings(String id, List<Destination> destinations, boolean encrypted,
                           RetentionRule retention, Schedule schedule) {
        this.id = Objects.requireNonNull(id, "id");
        this.destinations = List.copyOf(destinations);
        this.encrypted = encrypted;
        this.retention = copy(retention);
        this.schedule = schedule;
    }

    /**
     * New settings with a fresh id, no destination, no encryption, every backup kept, and no
     * schedule of their own.
     */
    public static BackupSettings create() {
        return new BackupSettings(UUID.randomUUID().toString(), List.of(), false, RetentionRule.unlimited(), null);
    }

    // ------------------------------------------------------------------ JSON

    public static BackupSettings read(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return read(in);
        }
    }

    public static BackupSettings read(InputStream in) throws IOException {
        return fromJson(MAPPER.readValue(in, Json.class));
    }

    public static BackupSettings fromJson(String json) throws IOException {
        return fromJson(MAPPER.readValue(json, Json.class));
    }

    /**
     * Writes the settings to {@code file} through a temporary file beside it, so a crash leaves
     * the old settings or the new ones, never half of them.
     */
    public void write(Path file) throws IOException {
        Path target = file.toAbsolutePath().normalize();
        Files.createDirectories(target.getParent());
        Path partial = Files.createTempFile(target.getParent(), target.getFileName() + ".", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(partial)) {
                MAPPER.writeValue(out, toJsonModel());
            }
            try {
                Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    public String toJson() {
        try {
            return MAPPER.writeValueAsString(toJsonModel());
        } catch (IOException e) {
            throw new IllegalStateException("Settings could not be written as JSON", e);
        }
    }

    private static BackupSettings fromJson(Json json) throws IOException {
        if (json.formatVersion() > FORMAT_VERSION) {
            throw new IOException("These backup settings were written by a newer version (format "
                    + json.formatVersion() + "); this one reads format " + FORMAT_VERSION);
        }
        if (json.id() == null || json.id().isBlank()) {
            throw new IOException("These backup settings have no id");
        }
        List<Destination> destinations = new ArrayList<>();
        if (json.destinations() != null) {
            for (Destination each : json.destinations()) {
                if (each.id() == null || each.type() == null || each.name() == null) {
                    throw new IOException("A destination in these backup settings lacks its id, type or name");
                }
                destinations.add(each);
            }
        }
        return new BackupSettings(json.id(), destinations, json.encrypted(),
                json.retention() != null ? json.retention().toRule() : RetentionRule.unlimited(),
                json.schedule() != null ? json.schedule().toSchedule() : null);
    }

    private Json toJsonModel() {
        return new Json(FORMAT_VERSION, id, destinations, encrypted, RetentionJson.of(retention),
                schedule != null ? ScheduleJson.of(schedule) : null);
    }

    // ------------------------------------------------------------- the values

    /** Names this settings' secrets in the {@link SecretStore}. Never changes. */
    public String getId() {
        return id;
    }

    public List<Destination> getDestinations() {
        return destinations;
    }

    public Optional<Destination> findDestination(String destinationId) {
        return destinations.stream().filter(d -> d.id().equals(destinationId)).findFirst();
    }

    public boolean isEncrypted() {
        return encrypted;
    }

    /** A copy; change it and pass it to {@link #withRetention}. */
    public RetentionRule getRetention() {
        return copy(retention);
    }

    /** The schedule, or empty when the settings leave it to the job's builder. */
    public Optional<Schedule> getSchedule() {
        return Optional.ofNullable(schedule);
    }

    public BackupSettings withDestinations(List<Destination> replacement) {
        return new BackupSettings(id, replacement, encrypted, retention, schedule);
    }

    public BackupSettings withEncrypted(boolean on) {
        return new BackupSettings(id, destinations, on, retention, schedule);
    }

    public BackupSettings withRetention(RetentionRule rule) {
        return new BackupSettings(id, destinations, encrypted, Objects.requireNonNull(rule, "rule"), schedule);
    }

    /** {@code null} leaves the schedule to the job's builder. */
    public BackupSettings withSchedule(Schedule replacement) {
        return new BackupSettings(id, destinations, encrypted, retention, replacement);
    }

    // ------------------------------------------------------------ making a job

    /**
     * Gives {@code job} these settings: adds their destinations to the ones it has, and sets its
     * encryption, its retention and, when these settings have one, its schedule.
     *
     * @throws BackupException.Configuration when a destination's type is missing or lacks a
     *         required field, two destinations share a name, or encryption is on and the
     *         password is not in {@code secrets}
     */
    public BackupJob.Builder applyTo(BackupJob.Builder job, SecretStore secrets) throws IOException {
        // The encryptor first: it holds nothing to close if the destinations then fail.
        Encryptor encryptor = createEncryptor(secrets);
        List<StorageProvider> providers = createDestinations(secrets);
        job.destinations(providers)
                .encryptor(encryptor)
                .retention(createRetention());
        if (schedule != null) {
            job.schedule(schedule);
        }
        return job;
    }

    public List<StorageProvider> createDestinations(SecretStore secrets) throws IOException {
        Set<String> names = new HashSet<>();
        for (Destination each : destinations) {
            if (!names.add(each.name())) {
                throw new BackupException.Configuration("Two destinations are named '" + each.name() + "'");
            }
        }
        List<StorageProvider> providers = new ArrayList<>(destinations.size());
        try {
            for (Destination each : destinations) {
                providers.add(createDestination(each, secrets));
            }
        } catch (IOException | RuntimeException e) {
            for (StorageProvider made : providers) {
                try {
                    made.close();
                } catch (Exception closing) {
                    e.addSuppressed(closing);
                }
            }
            throw e;
        }
        return providers;
    }

    /** Makes one destination, its secrets read from {@code secrets}. The caller closes it. */
    public StorageProvider createDestination(Destination destination, SecretStore secrets) throws IOException {
        DestinationType type = DestinationTypes.require(destination.type());
        Map<String, String> values = new HashMap<>(destination.options());
        for (DestinationType.Field field : type.fields()) {
            if (field.isSecret()) {
                Optional<char[]> secret = secrets.get(secretKey(destination, field.key()));
                if (secret.isPresent()) {
                    values.put(field.key(), new String(secret.get()));
                    Arrays.fill(secret.get(), '\0');
                }
            }
            String value = values.get(field.key());
            if (field.required() && (value == null || value.isBlank())) {
                throw new BackupException.Configuration("Destination '" + destination.name() + "' needs "
                        + field.label() + (field.isSecret() ? ", which is not in the secret store" : ""));
            }
        }
        return type.create(destination.name(), values);
    }

    /**
     * The job's encryption. On: encrypts with the password and decrypts with it or any earlier
     * one. Off, after it was on: writes new backups in the clear and still decrypts the old ones.
     * Never on: {@link NoEncryption}.
     */
    public Encryptor createEncryptor(SecretStore secrets) throws IOException {
        Optional<char[]> current = secrets.get(passwordKey());
        List<char[]> earlier = earlierPasswords(secrets);
        try {
            if (encrypted) {
                if (current.isEmpty()) {
                    throw new BackupException.Configuration("Encryption is on, but its password is not in the"
                            + " secret store. Enter the password again in the backup settings.");
                }
                return AesGcmEncryptor.withPasswords(current.get(), distinct(current.get(), earlier));
            }
            List<char[]> all = new ArrayList<>();
            current.ifPresent(all::add);
            all.addAll(earlier);
            return all.isEmpty() ? NoEncryption.INSTANCE : AesGcmEncryptor.decryptOnly(distinct(null, all));
        } finally {
            current.ifPresent(value -> Arrays.fill(value, '\0'));
            earlier.forEach(value -> Arrays.fill(value, '\0'));
        }
    }

    /** Keeps everything when no rule is on. */
    public RetentionPolicy createRetention() {
        return retention.isEnabled() ? RetentionPolicies.of(copy(retention)) : RetentionPolicy.KEEP_ALL;
    }

    // ---------------------------------------------------------------- secrets

    /** The key under which {@code destination}'s secret field {@code field} is stored. */
    public String secretKey(Destination destination, String field) {
        return id + "/destinations/" + destination.id() + "/" + field;
    }

    /** The key under which the encryption password is stored. */
    public String passwordKey() {
        return id + "/encryption/password";
    }

    private String earlierPasswordKey(int number) {
        return passwordKey() + "." + number;
    }

    public boolean hasPassword(SecretStore secrets) throws IOException {
        Optional<char[]> current = secrets.get(passwordKey());
        current.ifPresent(value -> Arrays.fill(value, '\0'));
        return current.isPresent();
    }

    /**
     * Makes {@code password} the encryption password. The one it replaces, if any and if
     * different, is kept among the earlier ones, so backups made with it still restore. Nothing
     * is ever removed from the history.
     */
    public void changePassword(SecretStore secrets, char[] password) throws IOException {
        if (password == null || password.length == 0) {
            throw new BackupException.Configuration("Encryption password must not be empty");
        }
        Optional<char[]> current = secrets.get(passwordKey());
        try {
            if (current.isPresent() && !Arrays.equals(current.get(), password)) {
                // Kept before the new one is written: a crash between the two leaves the old
                // password in both places, never in neither.
                secrets.put(earlierPasswordKey(nextEarlierNumber(secrets)), current.get());
            }
            secrets.put(passwordKey(), password);
        } finally {
            current.ifPresent(value -> Arrays.fill(value, '\0'));
        }
    }

    /** The passwords the current one replaced, the most recent first. The arrays are the caller's to clear. */
    public List<char[]> earlierPasswords(SecretStore secrets) throws IOException {
        List<char[]> found = new ArrayList<>();
        for (int number = 1; number <= MAX_EARLIER_PASSWORDS; number++) {
            Optional<char[]> each = secrets.get(earlierPasswordKey(number));
            if (each.isEmpty()) {
                break;
            }
            found.add(each.get());
        }
        Collections.reverse(found);
        return found;
    }

    private int nextEarlierNumber(SecretStore secrets) throws IOException {
        for (int number = 1; number <= MAX_EARLIER_PASSWORDS; number++) {
            Optional<char[]> each = secrets.get(earlierPasswordKey(number));
            if (each.isEmpty()) {
                return number;
            }
            Arrays.fill(each.get(), '\0');
        }
        throw new IOException("The secret store already holds " + MAX_EARLIER_PASSWORDS + " earlier passwords");
    }

    /** Removes {@code destination}'s secrets from {@code secrets}, as when it is removed from the settings. */
    public void forgetSecrets(Destination destination, SecretStore secrets) throws IOException {
        Optional<DestinationType> type = DestinationTypes.find(destination.type());
        if (type.isEmpty()) {
            return;
        }
        for (DestinationType.Field field : type.get().fields()) {
            if (field.isSecret()) {
                secrets.remove(secretKey(destination, field.key()));
            }
        }
    }

    /** {@code passwords} without repeats, and without {@code except}; tried once each is enough. */
    private static List<char[]> distinct(char[] except, List<char[]> passwords) {
        List<char[]> kept = new ArrayList<>();
        for (char[] each : passwords) {
            boolean seen = (except != null && Arrays.equals(except, each))
                    || kept.stream().anyMatch(k -> Arrays.equals(k, each));
            if (!seen) {
                kept.add(each);
            }
        }
        return kept;
    }

    private static RetentionRule copy(RetentionRule rule) {
        return new RetentionRule()
                .setKeepLast(rule.getKeepLast())
                .setMaxAge(rule.getMaxAge())
                .setKeepDaily(rule.getKeepDaily())
                .setKeepWeekly(rule.getKeepWeekly())
                .setKeepMonthly(rule.getKeepMonthly())
                .setKeepYearly(rule.getKeepYearly())
                .setMinimumKept(rule.getMinimumKept());
    }

    @Override
    public String toString() {
        return "BackupSettings[" + id + ", " + destinations.size() + " destination(s)"
                + (encrypted ? ", encrypted" : "") + "]";
    }

    // ------------------------------------------------------------ destinations

    /**
     * One destination in the settings.
     *
     * @param id      names its secrets; never changes, even when it is renamed
     * @param type    its {@link DestinationType#id()}
     * @param name    the name its copies are recorded under; unique within the settings
     * @param options its fields other than secrets, by key
     */
    public record Destination(String id, String type, String name, Map<String, String> options) {

        public Destination {
            options = options == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(options));
        }

        /** A new destination, with a fresh id. */
        public static Destination create(String type, String name, Map<String, String> options) {
            return new Destination(UUID.randomUUID().toString(), Objects.requireNonNull(type, "type"),
                    Objects.requireNonNull(name, "name"), options);
        }

        /** A new local folder or network share. */
        public static Destination local(String name, Path folder) {
            return create(LocalDestinationType.ID, name, Map.of(LocalDestinationType.PATH, folder.toString()));
        }

        public Destination withName(String replacement) {
            return new Destination(id, type, replacement, options);
        }

        public Destination withOptions(Map<String, String> replacement) {
            return new Destination(id, type, name, replacement);
        }
    }

    // -------------------------------------------------------------- the file

    private record Json(int formatVersion, String id, List<Destination> destinations, boolean encrypted,
                        RetentionJson retention, ScheduleJson schedule) {
    }

    private record RetentionJson(int keepLast, int keepDaily, int keepWeekly, int keepMonthly, int keepYearly,
                                 Duration maxAge, Integer minimumKept) {

        static RetentionJson of(RetentionRule rule) {
            return new RetentionJson(rule.getKeepLast(), rule.getKeepDaily(), rule.getKeepWeekly(),
                    rule.getKeepMonthly(), rule.getKeepYearly(), rule.getMaxAge(), rule.getMinimumKept());
        }

        RetentionRule toRule() {
            return new RetentionRule()
                    .setKeepLast(keepLast)
                    .setKeepDaily(keepDaily)
                    .setKeepWeekly(keepWeekly)
                    .setKeepMonthly(keepMonthly)
                    .setKeepYearly(keepYearly)
                    .setMaxAge(maxAge)
                    .setMinimumKept(minimumKept != null ? minimumKept : 1);
        }
    }

    /**
     * A {@link Schedule}. The zone is written only when it is not the machine's own, so a
     * schedule made in the machine's zone follows the machine: "every day at 2:30" stays 2:30
     * on a laptop that moves.
     */
    private record ScheduleJson(Schedule.Kind kind, String cron, String zone, Duration interval,
                                Duration firstDelay, Duration catchUpDelay) {

        static ScheduleJson of(Schedule schedule) {
            String zone = schedule.getZone().equals(ZoneId.systemDefault()) ? null : schedule.getZone().getId();
            return switch (schedule.getKind()) {
                case MANUAL -> new ScheduleJson(Schedule.Kind.MANUAL, null, null, null, null, null);
                case CRON -> new ScheduleJson(Schedule.Kind.CRON, schedule.getCron(), zone, null, null,
                        schedule.getCatchUpDelay());
                case FIXED_INTERVAL -> new ScheduleJson(Schedule.Kind.FIXED_INTERVAL, null, null,
                        schedule.getInterval(),
                        schedule.firstDelay().equals(schedule.getInterval()) ? null : schedule.firstDelay(),
                        schedule.getCatchUpDelay());
            };
        }

        Schedule toSchedule() throws IOException {
            Schedule.Kind which = kind != null ? kind : Schedule.Kind.MANUAL;
            Schedule schedule = switch (which) {
                case MANUAL -> Schedule.manual();
                case CRON -> {
                    if (cron == null) {
                        throw new IOException("A cron schedule in these backup settings has no expression");
                    }
                    yield zone != null ? Schedule.cron(cron, ZoneId.of(zone)) : Schedule.cron(cron);
                }
                case FIXED_INTERVAL -> {
                    if (interval == null) {
                        throw new IOException("An interval schedule in these backup settings has no interval");
                    }
                    yield Schedule.every(interval, firstDelay != null ? firstDelay : interval);
                }
            };
            return catchUpDelay != null && schedule.isAutomatic() ? schedule.catchUpIfMissed(catchUpDelay) : schedule;
        }
    }
}
