package io.github.mohamedsalah13.backupmanager.spring;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.catalog.BackupManifest;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.RestoreTest;
import io.github.mohamedsalah13.backupmanager.core.model.Schedule;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BackupAutoConfigurationTest {

    @TempDir
    Path temp;

    private ApplicationContextRunner runner;
    private Path sourceDir;

    @BeforeEach
    void setUp() throws IOException {
        sourceDir = Files.createDirectories(temp.resolve("data"));
        Files.writeString(sourceDir.resolve("report.txt"), "quarterly figures");

        runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BackupAutoConfiguration.class))
                .withPropertyValues("backup.storage-root=" + temp.resolve("state").toString()
                        .replace('\\', '/'));
    }

    private String[] fileJobProperties(String jobName) {
        return new String[]{
                "backup.jobs." + jobName + ".source.type=files",
                "backup.jobs." + jobName + ".source.paths[0]="
                        + sourceDir.toString().replace('\\', '/'),
                "backup.jobs." + jobName + ".destinations[0].type=local",
                "backup.jobs." + jobName + ".destinations[0].path="
                        + temp.resolve("backups").toString().replace('\\', '/')
        };
    }

    @Test
    void createsAManagerFromProperties() {
        runner.withPropertyValues(fileJobProperties("docs")).run(context -> {
            assertThat(context).hasSingleBean(BackupManager.class);
            BackupManager manager = context.getBean(BackupManager.class);
            assertThat(manager.getJobs()).hasSize(1);
            assertThat(manager.getJob("docs")).isPresent();
        });
    }

    @Test
    void backsUpUsingThePropertiesConfiguration() {
        runner.withPropertyValues(fileJobProperties("docs")).run(context -> {
            BackupManager manager = context.getBean(BackupManager.class);

            BackupRecord record = manager.backupNow("docs");

            assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
            assertThat(record.availableLocations()).hasSize(1);
        });
    }

    @Test
    void bindsTheScheduleFromCron() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.schedule.cron=0 0 3 * * *")
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    assertThat(job.getSchedule().getKind())
                            .isEqualTo(io.github.mohamedsalah13.backupmanager.core.model.Schedule.Kind.CRON);
                    assertThat(job.getSchedule().getCron()).isEqualTo("0 0 3 * * *");
                });
    }

    @Test
    void bindsRetentionRules() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.retention.keep-daily=7",
                        "backup.jobs.docs.retention.keep-weekly=4",
                        "backup.jobs.docs.retention.max-age-days=90")
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    assertThat(job.getRetention().describe())
                            .contains("gfs=7/4/0/0")
                            .contains("maxAge");
                });
    }

    @Test
    void bindsTheBackupTypeAndFullEvery() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.type=INCREMENTAL",
                        "backup.jobs.docs.full-every=7")
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    assertThat(job.getDefaultType()).isEqualTo(BackupType.INCREMENTAL);
                    assertThat(job.getFullEvery()).isEqualTo(7);
                });
    }

    @Test
    void enablesEncryptionWhenAPasswordIsSet() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.encryption.password=from-yaml")
                .run(context -> {
                    BackupManager manager = context.getBean(BackupManager.class);
                    assertThat(manager.getJob("docs").orElseThrow().getEncryptor().isEnabled()).isTrue();

                    BackupRecord record = manager.backupNow("docs");
                    assertThat(record.isEncrypted()).isTrue();
                    assertThat(record.getFileName()).endsWith(".enc");
                });
    }

    @Test
    void leavesEncryptionOffWhenNoPasswordIsSet() {
        runner.withPropertyValues(fileJobProperties("docs")).run(context -> {
            BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
            assertThat(job.getEncryptor().isEnabled()).isFalse();
        });
    }

    @Test
    void selectsTheCompressionCodec() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.compression=bzip2")
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    assertThat(job.getCompressor().id()).isEqualTo("bzip2");
                });
    }

    @Test
    void backsOffEntirelyWhenDisabled() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(BackupManager.class));
    }

    @Test
    void jobBeansTakePrecedenceOverProperties() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withUserConfiguration(ProgrammaticJobConfig.class)
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    // The bean sets a distinctive prefix the properties entry does not.
                    assertThat(job.getPathPrefix()).isEqualTo("from-the-bean");
                });
    }

    @Test
    void reportsAMissingRequiredPropertyByName() {
        runner.withPropertyValues(
                        "backup.jobs.broken.source.type=mysql",
                        "backup.jobs.broken.destinations[0].type=local",
                        "backup.jobs.broken.destinations[0].path="
                                + temp.resolve("b").toString().replace('\\', '/'))
                .run(context -> assertThat(context).getFailure()
                        .rootCause()
                        .isInstanceOf(BackupException.Configuration.class)
                        .hasMessageContaining("backup.jobs.broken.source.database"));
    }

    @Test
    void reportsAnUnknownSourceTypeClearly() {
        runner.withPropertyValues(
                        "backup.jobs.broken.source.type=oracle",
                        "backup.jobs.broken.destinations[0].type=local",
                        "backup.jobs.broken.destinations[0].path="
                                + temp.resolve("b").toString().replace('\\', '/'))
                .run(context -> assertThat(context).getFailure()
                        .rootCause()
                        .hasMessageContaining("Unknown source type 'oracle'"));
    }

    @Test
    void reportsAJobWithNoDestination() {
        runner.withPropertyValues(
                        "backup.jobs.broken.source.type=files",
                        "backup.jobs.broken.source.paths[0]=" + sourceDir.toString().replace('\\', '/'))
                .run(context -> assertThat(context).getFailure()
                        .rootCause()
                        .hasMessageContaining("has no destinations"));
    }

    @Test
    void supportsSeveralDestinations() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.destinations[1].type=local",
                        "backup.jobs.docs.destinations[1].name=secondary",
                        "backup.jobs.docs.destinations[1].path="
                                + temp.resolve("backups2").toString().replace('\\', '/'))
                .run(context -> {
                    BackupManager manager = context.getBean(BackupManager.class);
                    assertThat(manager.getJob("docs").orElseThrow().getDestinations()).hasSize(2);

                    BackupRecord record = manager.backupNow("docs");
                    assertThat(record.availableLocations()).hasSize(2);
                });
    }

    @Test
    void doesNotCreateADisabledJobAtAll() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.enabled=false")
                .run(context -> {
                    BackupManager manager = context.getBean(BackupManager.class);
                    assertThat(manager.getJob("docs")).isEmpty();
                    assertThat(manager.getJobs()).isEmpty();
                });
    }

    @Test
    void aDisabledJobDoesNotRequireItsOptionalModule() {
        // The reason a disabled job is skipped rather than built-and-flagged: a fully
        // written cloud job must be leavable in the file until its credentials exist,
        // without dragging the SDK onto the classpath.
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.offsite.enabled=false",
                        "backup.jobs.offsite.source.type=files",
                        "backup.jobs.offsite.source.paths[0]="
                                + sourceDir.toString().replace('\\', '/'),
                        "backup.jobs.offsite.destinations[0].type=s3",
                        "backup.jobs.offsite.destinations[0].bucket=not-configured-yet")
                .withClassLoader(new org.springframework.boot.test.context.FilteredClassLoader(
                        "io.github.mohamedsalah13.backupmanager.storage.s3"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    BackupManager manager = context.getBean(BackupManager.class);
                    assertThat(manager.getJobs()).hasSize(1);
                    assertThat(manager.getJob("docs")).isPresent();
                });
    }

    @Test
    void anEnabledJobWithNoScheduleIsManualOnly() {
        // The other half of the contract: this job exists and can be triggered by hand,
        // it simply never fires on its own.
        runner.withPropertyValues(fileJobProperties("docs")).run(context -> {
            BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();

            assertThat(job.isEnabled()).isTrue();
            assertThat(job.getSchedule().isAutomatic()).isFalse();
            assertThat(context.getBean(BackupManager.class).backupNow("docs").getStatus())
                    .isEqualTo(BackupStatus.SUCCESS);
        });
    }

    // --------------------------------------------- #16 catch-up and shutdown

    @Test
    void bindsCatchingUpAMissedRun() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.schedule.cron=0 30 2 * * *",
                        "backup.jobs.docs.schedule.catch-up-if-missed=true",
                        "backup.jobs.docs.schedule.catch-up-delay=5m")
                .run(context -> {
                    Schedule schedule = context.getBean(BackupManager.class).getJob("docs").orElseThrow().getSchedule();
                    assertThat(schedule.isCatchUpIfMissed()).isTrue();
                    assertThat(schedule.getCatchUpDelay()).isEqualTo(Duration.ofMinutes(5));
                    assertThat(schedule.getCron()).isEqualTo("0 30 2 * * *");
                });
    }

    @Test
    void catchingUpWaitsAMinuteUnlessToldOtherwise() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.schedule.fixed-rate=6h",
                        "backup.jobs.docs.schedule.catch-up-if-missed=true")
                .run(context -> assertThat(context.getBean(BackupManager.class).getJob("docs").orElseThrow()
                        .getSchedule().getCatchUpDelay()).isEqualTo(Schedule.DEFAULT_CATCH_UP_DELAY));
    }

    @Test
    void refusesToCatchUpAJobWithNoSchedule() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.schedule.catch-up-if-missed=true")
                .run(context -> assertThat(context).getFailure()
                        .rootCause()
                        .isInstanceOf(BackupException.Configuration.class)
                        .hasMessageContaining("Job 'docs'")
                        .hasMessageContaining("catch-up-if-missed"));
    }

    @Test
    void closingTheContextBacksUpTheJobsThatAskForIt() throws IOException {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.backup-on-shutdown=true",
                        "backup.jobs.docs.shutdown-max-wait=30s")
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    assertThat(job.isBackupOnShutdown()).isTrue();
                    assertThat(job.getShutdownBackupWait()).isEqualTo(Duration.ofSeconds(30));
                    assertThat(artifactsIn(temp.resolve("backups"))).isEmpty();
                });

        // The runner closes the context once the callback returns.
        assertThat(artifactsIn(temp.resolve("backups"))).hasSize(1);
    }

    @Test
    void theShutdownWaitDefaultsToAMinute() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.backup-on-shutdown=true")
                .run(context -> assertThat(context.getBean(BackupManager.class).getJob("docs").orElseThrow()
                        .getShutdownBackupWait()).isEqualTo(Duration.ofMinutes(1)));
    }

    @Test
    void aJobThatDoesNotAskIsNotBackedUpAtShutdown() throws IOException {
        runner.withPropertyValues(fileJobProperties("docs")).run(context ->
                assertThat(context.getBean(BackupManager.class).getJob("docs").orElseThrow()
                        .isBackupOnShutdown()).isFalse());

        assertThat(artifactsIn(temp.resolve("backups"))).isEmpty();
    }

    @Test
    void aChildContextClosingDoesNotSetOffTheShutdownBackups() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.backup-on-shutdown=true")
                .run(context -> {
                    // Such as Actuator's context on a separate management port: its closing
                    // reaches this context's listeners too.
                    try (GenericApplicationContext child = new GenericApplicationContext()) {
                        child.setParent(context);
                        child.refresh();
                    }
                    assertThat(artifactsIn(temp.resolve("backups"))).isEmpty();
                });
    }

    // --------------------------------------------- #23 scheduled restore tests

    @Test
    void bindsARestoreTestOnItsOwnSchedule() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues(
                        "backup.jobs.docs.schedule.cron=0 30 2 * * *",
                        "backup.jobs.docs.restore-test.cron=0 0 4 * * SUN",
                        "backup.jobs.docs.restore-test.method=scratch",
                        "backup.jobs.docs.restore-test.catch-up-if-missed=true")
                .run(context -> {
                    BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
                    assertThat(job.getRestoreTestSchedule().getCron()).isEqualTo("0 0 4 * * SUN");
                    assertThat(job.getRestoreTestSchedule().isCatchUpIfMissed()).isTrue();
                    assertThat(job.getRestoreTestMethod()).isEqualTo(RestoreTest.Method.SCRATCH);
                    assertThat(job.getSchedule().getCron()).isEqualTo("0 30 2 * * *");
                });
    }

    @Test
    void aJobWithNoRestoreTestScheduleIsTestedOnlyWhenAsked() {
        runner.withPropertyValues(fileJobProperties("docs")).run(context -> {
            BackupJob job = context.getBean(BackupManager.class).getJob("docs").orElseThrow();
            assertThat(job.getRestoreTestSchedule().isAutomatic()).isFalse();
            assertThat(job.getRestoreTestMethod()).isEqualTo(RestoreTest.Method.READ);
        });
    }

    @Test
    void refusesToCatchUpARestoreTestWithNoSchedule() {
        runner.withPropertyValues(fileJobProperties("docs"))
                .withPropertyValues("backup.jobs.docs.restore-test.catch-up-if-missed=true")
                .run(context -> assertThat(context).getFailure()
                        .rootCause()
                        .isInstanceOf(BackupException.Configuration.class)
                        .hasMessageContaining("Job 'docs'")
                        .hasMessageContaining("restore-test.catch-up-if-missed"));
    }

    private static List<Path> artifactsIn(Path folder) throws IOException {
        if (!Files.exists(folder)) {
            return List.of();
        }
        try (var files = Files.walk(folder)) {
            return files.filter(Files::isRegularFile)
                    .filter(p -> !BackupManifest.isManifest(p.getFileName().toString()))
                    .toList();
        }
    }

    @Configuration
    static class ProgrammaticJobConfig {

        @Bean
        BackupJob docs(@org.springframework.beans.factory.annotation.Value("${java.io.tmpdir}") String tmp) {
            Path root = Path.of(tmp, "bm-bean-test");
            return BackupJob.builder("docs")
                    .source(new FileSystemBackupSource(root))
                    .destination(new LocalStorageProvider("bean-disk", root.resolve("out")))
                    .pathPrefix("from-the-bean")
                    .build();
        }
    }
}
