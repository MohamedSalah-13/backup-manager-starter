package io.github.mohamedsalah13.backupmanager.core;

import io.github.mohamedsalah13.backupmanager.core.api.BackupListener;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupProgress;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressMessage;
import io.github.mohamedsalah13.backupmanager.core.model.ProgressStep;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Progress names its step, so a user interface can word it in its own language (#15), while the
 * English text stays what it always was.
 */
class ProgressMessageTest {

    @TempDir
    Path temp;

    @Test
    void theEnglishIsTheTextTheLibraryAlwaysSent() {
        assertThat(ProgressStep.VALIDATING.with().toEnglish()).isEqualTo("Validating source and destinations");
        assertThat(ProgressStep.RETRYING_DUMP.with(2, 3).toEnglish()).isEqualTo("Retrying the dump (attempt 2 of 3)");
        assertThat(ProgressStep.STORING_AGAIN.with("nas", 2, 3).toEnglish()).isEqualTo("Storing on nas (attempt 2 of 3)");
        assertThat(ProgressStep.READ.with(ProgressMessage.size(1536)).toEnglish()).isEqualTo("Read 1.5 KB");
        // String concatenation never grouped digits, and the text keeps not doing so.
        assertThat(ProgressStep.EXECUTED_STATEMENTS.with(12345).toEnglish()).isEqualTo("Executed 12345 statements");
        assertThat(ProgressStep.FAILURE.with("Access denied for user 'backup'").toEnglish())
                .isEqualTo("Access denied for user 'backup'");
    }

    @Test
    void everyStepTakesTheArgumentsItsPatternNumbers() {
        Pattern argument = Pattern.compile("\\{(\\d+)}");
        for (ProgressStep step : ProgressStep.values()) {
            Matcher m = argument.matcher(step.getEnglishPattern());
            int count = 0;
            while (m.find()) {
                count = Math.max(count, Integer.parseInt(m.group(1)) + 1);
            }
            Object[] args = new Object[count];
            Arrays.setAll(args, i -> "a" + i);
            assertThat(step.with(args).toEnglish()).as(step.name()).doesNotContain("{").doesNotContain("'");
        }
    }

    @Test
    void anUpdateCarriesItsStepAndItsEnglish() {
        BackupProgress progress = BackupProgress.of("erp", BackupPhase.UPLOADING,
                ProgressStep.UPLOADING_PART.with(4, "S3"), 10, 20);

        assertThat(progress.detail()).isEqualTo("Uploading part 4 to S3");
        assertThat(progress.message().step()).isEqualTo(ProgressStep.UPLOADING_PART);
        assertThat(progress.message().args()).containsExactly(4, "S3");
        assertThat(progress.fraction()).isEqualTo(0.5);
        assertThat(BackupProgress.of("erp", BackupPhase.UPLOADING, "plain text").message()).isNull();
    }

    @Test
    void everyUpdateOfABackupAndARestoreNamesItsStep() throws Exception {
        Path files = Files.createDirectories(temp.resolve("files"));
        Files.writeString(files.resolve("a.txt"), "alpha");
        Files.writeString(files.resolve("b.txt"), "beta");
        List<BackupProgress> seen = new CopyOnWriteArrayList<>();

        try (BackupManager manager = BackupManager.builder()
                .storageRoot(temp.resolve("mgr"))
                .listener(new BackupListener() {
                    @Override
                    public void onProgress(BackupProgress progress) {
                        seen.add(progress);
                    }
                })
                .job(BackupJob.builder("docs")
                        .source(new FileSystemBackupSource(files).restoreTo(temp.resolve("restored")))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .build())
                .build()) {

            BackupRecord record = manager.backupNow("docs", BackupType.FULL, seen::add);
            assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
            manager.restore(record.getId(), new RestoreEngine.RestoreOptions(), seen::add);
        }

        assertThat(seen).extracting(p -> p.message() == null ? null : p.message().step())
                .contains(ProgressStep.VALIDATING, ProgressStep.READING_SOURCE, ProgressStep.STORING,
                        ProgressStep.BACKUP_COMPLETE, ProgressStep.FETCHING, ProgressStep.RESTORE_COMPLETE);
        assertThat(seen).allSatisfy(progress -> {
            assertThat(progress.message()).as("the step of \"%s\"", progress.detail()).isNotNull();
            assertThat(progress.detail()).isEqualTo(progress.message().toEnglish());
        });
    }
}
