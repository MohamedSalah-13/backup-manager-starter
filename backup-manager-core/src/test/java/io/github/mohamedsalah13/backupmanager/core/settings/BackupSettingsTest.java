package io.github.mohamedsalah13.backupmanager.core.settings;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.RetentionRule;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings.Destination;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Settings a user chooses (#19): saved without a secret in them, and made into a job whose
 * backups still restore after the password changes or encryption is turned off.
 */
class BackupSettingsTest {

    private static final String JOB = "documents";

    @TempDir
    Path temp;

    private final InMemorySecretStore secrets = new InMemorySecretStore();
    private Path documents;
    private Path restored;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws IOException {
        documents = Files.createDirectories(temp.resolve("documents"));
        restored = temp.resolve("restored");
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    // ------------------------------------------------------------ the file

    @Test
    void theFileHoldsNoSecret() throws IOException {
        BackupSettings settings = BackupSettings.create()
                .withDestinations(List.of(vault("vault")))
                .withEncrypted(true);
        settings.changePassword(secrets, "correct horse battery staple".toCharArray());
        secrets.put(settings.secretKey(settings.getDestinations().get(0), "token"), VaultDestinationType.TOKEN.toCharArray());

        Path file = temp.resolve("settings.json");
        settings.write(file);

        String written = Files.readString(file);
        assertThat(written).doesNotContain("correct horse").doesNotContain(VaultDestinationType.TOKEN);
        assertThat(written).contains("\"encrypted\" : true").contains("test-vault");
        try (var leftovers = Files.list(temp)) {
            assertThat(leftovers.map(p -> p.getFileName().toString())).noneMatch(name -> name.endsWith(".tmp"));
        }
    }

    @Test
    void everythingComesBackFromTheFile() throws IOException {
        BackupSettings settings = BackupSettings.create()
                .withDestinations(List.of(Destination.local("disk", temp.resolve("backups")), vault("vault")))
                .withEncrypted(true)
                .withRetention(RetentionRule.gfs(7, 4, 6, 1).setKeepLast(3)
                        .setMaxAge(Duration.ofDays(90)).setMinimumKept(2))
                .withSchedule(Schedule.every(Duration.ofHours(6), Duration.ofMinutes(10))
                        .catchUpIfMissed(Duration.ofMinutes(5)));
        Path file = temp.resolve("settings.json");
        settings.write(file);

        BackupSettings read = BackupSettings.read(file);

        assertThat(read.getId()).isEqualTo(settings.getId());
        assertThat(read.getDestinations()).isEqualTo(settings.getDestinations());
        assertThat(read.isEncrypted()).isTrue();
        RetentionRule retention = read.getRetention();
        assertThat(List.of(retention.getKeepLast(), retention.getKeepDaily(), retention.getKeepWeekly(),
                retention.getKeepMonthly(), retention.getKeepYearly(), retention.getMinimumKept()))
                .containsExactly(3, 7, 4, 6, 1, 2);
        assertThat(retention.getMaxAge()).isEqualTo(Duration.ofDays(90));
        Schedule schedule = read.getSchedule().orElseThrow();
        assertThat(schedule.getKind()).isEqualTo(Schedule.Kind.FIXED_INTERVAL);
        assertThat(schedule.getInterval()).isEqualTo(Duration.ofHours(6));
        assertThat(schedule.firstDelay()).isEqualTo(Duration.ofMinutes(10));
        assertThat(schedule.getCatchUpDelay()).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void aScheduleInTheMachinesZoneFollowsTheMachineAndAnotherZoneIsKept() throws IOException {
        BackupSettings local = BackupSettings.create().withSchedule(Schedule.dailyAt(2, 30));
        assertThat(local.toJson()).doesNotContain("zone");
        assertThat(BackupSettings.fromJson(local.toJson()).getSchedule().orElseThrow().getZone())
                .isEqualTo(ZoneId.systemDefault());

        ZoneId elsewhere = ZoneId.systemDefault().getId().equals("Asia/Tokyo")
                ? ZoneId.of("America/Lima") : ZoneId.of("Asia/Tokyo");
        BackupSettings pinned = BackupSettings.create().withSchedule(Schedule.cron("0 30 2 * * *", elsewhere));
        assertThat(BackupSettings.fromJson(pinned.toJson()).getSchedule().orElseThrow().getZone()).isEqualTo(elsewhere);
    }

    @Test
    void settingsWithoutAScheduleLeaveTheJobsOwn() throws IOException {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(disk()));

        BackupJob job = settings.applyTo(BackupJob.builder(JOB).source(source()).dailyAt(4, 0), secrets).build();

        assertThat(BackupSettings.fromJson(settings.toJson()).getSchedule()).isEmpty();
        assertThat(job.getSchedule().getCron()).isEqualTo("0 0 4 * * *");
    }

    @Test
    void aFileFromANewerVersionIsRefused() {
        String newer = BackupSettings.create().toJson().replace("\"formatVersion\" : 1", "\"formatVersion\" : 2");

        assertThatThrownBy(() -> BackupSettings.fromJson(newer))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("newer version");
    }

    // ------------------------------------------------------- making the job

    @Test
    void aJobFromTheSettingsBacksUpEncryptedAndRestores() throws Exception {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(disk())).withEncrypted(true);
        settings.changePassword(secrets, "first".toCharArray());
        start(settings);

        BackupRecord record = backup("one");

        assertThat(record.isEncrypted()).isTrue();
        assertThat(record.getFileName()).endsWith(".enc");
        assertThat(restore(record)).isEqualTo("one");
    }

    @Test
    void aChangedPasswordStillRestoresTheBackupsMadeBeforeIt() throws Exception {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(disk())).withEncrypted(true);
        settings.changePassword(secrets, "first".toCharArray());
        start(settings);
        BackupRecord before = backup("before the change");

        settings.changePassword(secrets, "second".toCharArray());
        manager.registerJob(job(settings));
        BackupRecord after = backup("after the change");

        assertThat(restore(before)).isEqualTo("before the change");
        assertThat(restore(after)).isEqualTo("after the change");
        assertThat(settings.earlierPasswords(secrets)).extracting(String::new).containsExactly("first");

        // Without the earlier password the old backup is lost: what the history is for.
        manager.registerJob(BackupJob.builder(JOB).source(source()).destination(settings.createDestinations(secrets).get(0))
                .encryptWithPassword("second").maxRetries(0).build());
        assertThatThrownBy(() -> restore(before)).hasMessageContaining("password is wrong");
    }

    @Test
    void turningEncryptionOffWritesInTheClearAndStillRestoresTheEncryptedOnes() throws Exception {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(disk())).withEncrypted(true);
        settings.changePassword(secrets, "kept".toCharArray());
        start(settings);
        BackupRecord encrypted = backup("encrypted");

        manager.registerJob(job(settings.withEncrypted(false)));
        BackupRecord clear = backup("in the clear");

        assertThat(clear.isEncrypted()).isFalse();
        assertThat(clear.getFileName()).doesNotEndWith(".enc");
        assertThat(restore(encrypted)).isEqualTo("encrypted");
        assertThat(restore(clear)).isEqualTo("in the clear");
    }

    @Test
    void encryptionOnWithoutAPasswordIsRefused() {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(disk())).withEncrypted(true);

        assertThatThrownBy(() -> job(settings))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("password is not in the secret store");
    }

    @Test
    void changingToTheSamePasswordKeepsNoCopyOfIt() throws IOException {
        BackupSettings settings = BackupSettings.create();
        settings.changePassword(secrets, "same".toCharArray());
        settings.changePassword(secrets, "same".toCharArray());
        settings.changePassword(secrets, "other".toCharArray());
        settings.changePassword(secrets, "third".toCharArray());

        assertThat(settings.earlierPasswords(secrets)).extracting(String::new).containsExactly("other", "same");
        assertThat(settings.hasPassword(secrets)).isTrue();
    }

    @Test
    void aDestinationsSecretComesFromTheStoreAndIsForgottenWithIt() throws IOException {
        Destination vault = vault("vault");
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(vault));
        String key = settings.secretKey(vault, "token");
        secrets.put(key, VaultDestinationType.TOKEN.toCharArray());

        settings.createDestinations(secrets).forEach(provider -> assertThat(provider.name()).isEqualTo("vault"));
        assertThat(VaultDestinationType.lastToken).isEqualTo(VaultDestinationType.TOKEN);

        settings.forgetSecrets(vault, secrets);
        assertThat(secrets.get(key)).isEmpty();
        assertThatThrownBy(() -> settings.createDestinations(secrets))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("needs Token, which is not in the secret store");
    }

    @Test
    void aDestinationWhoseModuleIsMissingNamesTheModule() {
        BackupSettings settings = BackupSettings.create()
                .withDestinations(List.of(Destination.create("s3", "offsite", Map.of("bucket", "backups"))));

        assertThatThrownBy(() -> job(settings))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("backup-manager-storage-s3");
    }

    @Test
    void twoDestinationsMayNotShareAName() {
        BackupSettings settings = BackupSettings.create()
                .withDestinations(List.of(disk(), Destination.local("disk", temp.resolve("other"))));

        assertThatThrownBy(() -> job(settings))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("Two destinations are named 'disk'");
    }

    @Test
    void retentionWithEveryRuleOffKeepsEverything() throws IOException {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(disk()));

        assertThat(job(settings).getRetention().selectForDeletion(List.of(), java.time.Clock.systemUTC())).isEmpty();
        assertThat(settings.getRetention().isEnabled()).isFalse();
    }

    // ---------------------------------------------------------------- helpers

    private Destination disk() {
        return Destination.local("disk", temp.resolve("backups"));
    }

    private Destination vault(String name) {
        return Destination.create(VaultDestinationType.ID, name, Map.of("folder", temp.resolve("vault").toString()));
    }

    private FileSystemBackupSource source() {
        return new FileSystemBackupSource(documents).restoreTo(restored);
    }

    private BackupJob job(BackupSettings settings) throws IOException {
        return settings.applyTo(BackupJob.builder(JOB).source(source()).maxRetries(0), secrets).build();
    }

    private void start(BackupSettings settings) throws IOException {
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("state"))
                .job(job(settings))
                .build();
    }

    private BackupRecord backup(String content) throws Exception {
        Files.writeString(documents.resolve("notes.txt"), content);
        // Artifact names are to the second.
        Thread.sleep(1100);
        BackupRecord record = manager.backupNow(JOB);
        assertThat(record.getStatus()).as("%s", record.getErrorMessage()).isEqualTo(BackupStatus.SUCCESS);
        return record;
    }

    private String restore(BackupRecord record) throws IOException {
        manager.restore(record.getId(), new RestoreEngine.RestoreOptions().setReplaceExisting(true),
                ProgressCallback.NOOP);
        // The file source restores each root under its own name.
        return Files.readString(restored.resolve("documents").resolve("notes.txt"));
    }
}
