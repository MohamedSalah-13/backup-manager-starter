package io.github.mohamedsalah13.backupmanager.core;

import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.RestoreContext;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Restoring a chain of file backups: a later backup replaces what an earlier one restored, so
 * every file comes back as it was last backed up, while a file that was at the target before
 * the restore is kept unless the restore replaces existing data.
 */
@Timeout(60)
class ChainRestoreTest {

    private static final String EDITED_INVOICES = "invoices, edited after the full backup";
    private static final String EDITED_NOTES = "notes, edited after the full backup";
    private static final String ADDED = "added after the full backup";
    private static final String CUSTOMERS = "customers, never changed";

    @TempDir
    Path temp;

    private Path sourceDir;
    private Path restoredRoot;
    private RecordingFiles source;
    private BackupManager manager;

    @BeforeEach
    void setUp() throws IOException {
        sourceDir = Files.createDirectories(temp.resolve("source"));
        Path restoreTarget = temp.resolve("restored");
        // A file backup restores each root into a folder named after it.
        restoredRoot = restoreTarget.resolve("source");

        Files.writeString(sourceDir.resolve("invoices.txt"), "invoices, as in the full backup");
        Files.writeString(sourceDir.resolve("customers.txt"), CUSTOMERS);
        Files.createDirectories(sourceDir.resolve("nested"));
        Files.writeString(sourceDir.resolve("nested/notes.txt"), "notes, as in the full backup");

        source = new RecordingFiles(sourceDir, restoreTarget);
        manager = BackupManager.builder()
                .storageRoot(temp.resolve("state"))
                .job(BackupJob.builder("files")
                        .source(source)
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        .build())
                .build();
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    static Stream<Arguments> chainsAndChoices() {
        return Stream.of(BackupType.INCREMENTAL, BackupType.DIFFERENTIAL)
                .flatMap(type -> Stream.of(true, false).map(replace -> Arguments.of(type, replace)));
    }

    @ParameterizedTest(name = "{0}, replaceExisting={1}")
    @MethodSource("chainsAndChoices")
    void aFileChangedAfterTheFullBackupComesBackWithItsNewestContent(BackupType type, boolean replaceExisting)
            throws IOException {
        BackupRecord later = fullThenChanged(type);

        restore(later, replaceExisting);

        assertThat(read("invoices.txt")).isEqualTo(EDITED_INVOICES);
        assertThat(read("nested/notes.txt")).isEqualTo(EDITED_NOTES);
        assertThat(read("late.txt")).isEqualTo(ADDED);
        assertThat(read("customers.txt")).isEqualTo(CUSTOMERS);
    }

    @ParameterizedTest
    @EnumSource(value = BackupType.class, names = {"INCREMENTAL", "DIFFERENTIAL"})
    void withoutReplaceExistingWhatWasAtTheTargetBeforehandIsKept(BackupType type) throws IOException {
        BackupRecord later = fullThenChanged(type);
        putAtTarget();

        restore(later, false);

        assertThat(read("customers.txt")).isEqualTo("the target's own customers");
        assertThat(read("invoices.txt")).isEqualTo("the target's own invoices");
        assertThat(read("late.txt")).isEqualTo("the target's own late file");
        // What the target lacked still comes back, in its newest version.
        assertThat(read("nested/notes.txt")).isEqualTo(EDITED_NOTES);
    }

    @ParameterizedTest
    @EnumSource(value = BackupType.class, names = {"INCREMENTAL", "DIFFERENTIAL"})
    void withReplaceExistingWhatWasAtTheTargetBeforehandIsReplaced(BackupType type) throws IOException {
        BackupRecord later = fullThenChanged(type);
        putAtTarget();

        restore(later, true);

        assertThat(read("customers.txt")).isEqualTo(CUSTOMERS);
        assertThat(read("invoices.txt")).isEqualTo(EDITED_INVOICES);
        // Only the later backup holds this one, and it is not the first of the chain.
        assertThat(read("late.txt")).isEqualTo(ADDED);
        assertThat(read("nested/notes.txt")).isEqualTo(EDITED_NOTES);
    }

    @ParameterizedTest(name = "replaceExisting={0}")
    @ValueSource(booleans = {true, false})
    void eachIncrementReplacesWhatTheOnesBeforeItRestored(boolean replaceExisting) throws IOException {
        BackupRecord full = backup(BackupType.FULL);
        sleep(1100);
        Files.writeString(sourceDir.resolve("invoices.txt"), "invoices, second version");
        Files.writeString(sourceDir.resolve("customers.txt"), "customers, second version");
        BackupRecord first = backup(BackupType.INCREMENTAL);
        sleep(1100);
        Files.writeString(sourceDir.resolve("invoices.txt"), "invoices, third version");
        BackupRecord second = backup(BackupType.INCREMENTAL);
        assertThat(first.getBaseRecordId()).isEqualTo(full.getId());
        assertThat(second.getBaseRecordId()).isEqualTo(first.getId());

        restore(second, replaceExisting);

        assertThat(read("invoices.txt")).isEqualTo("invoices, third version");
        // Changed by the middle backup only, which the last one did not touch.
        assertThat(read("customers.txt")).isEqualTo("customers, second version");
        assertThat(read("nested/notes.txt")).isEqualTo("notes, as in the full backup");
    }

    @ParameterizedTest(name = "replaceExisting={0}")
    @ValueSource(booleans = {true, false})
    void onlyTheFirstBackupOfAChainMayDropWhatIsThere(boolean replaceExisting) throws IOException {
        // What a database source acts on: dropping on a later backup would drop the earlier ones.
        BackupRecord later = fullThenChanged(BackupType.INCREMENTAL);

        restore(later, replaceExisting);

        assertThat(source.seen).containsExactly(
                "1 of 2, replaceExisting=" + replaceExisting,
                "2 of 2, replaceExisting=false");
    }

    @Test
    void aFullBackupOnItsOwnIsAChainOfOne() throws IOException {
        restore(backup(BackupType.FULL), true);

        assertThat(source.seen).containsExactly("1 of 1, replaceExisting=true");
    }

    /** A full backup, then files are changed and added, then a backup of {@code type} on top. */
    private BackupRecord fullThenChanged(BackupType type) throws IOException {
        BackupRecord full = backup(BackupType.FULL);
        // Artifact names are whole seconds, and an increment takes what changed after the full.
        sleep(1100);
        Files.writeString(sourceDir.resolve("invoices.txt"), EDITED_INVOICES);
        Files.writeString(sourceDir.resolve("nested/notes.txt"), EDITED_NOTES);
        Files.writeString(sourceDir.resolve("late.txt"), ADDED);

        BackupRecord later = backup(type);
        assertThat(later.getBaseRecordId()).isEqualTo(full.getId());
        return later;
    }

    /** One file at the target before the restore for each case: in the full only, in both, in the later only. */
    private void putAtTarget() throws IOException {
        Files.createDirectories(restoredRoot);
        Files.writeString(restoredRoot.resolve("customers.txt"), "the target's own customers");
        Files.writeString(restoredRoot.resolve("invoices.txt"), "the target's own invoices");
        Files.writeString(restoredRoot.resolve("late.txt"), "the target's own late file");
    }

    private BackupRecord backup(BackupType type) {
        BackupRecord record = manager.backupNow("files", type, null);
        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getType()).isEqualTo(type);
        return record;
    }

    private void restore(BackupRecord record, boolean replaceExisting) {
        manager.restore(record.getId(),
                new RestoreEngine.RestoreOptions().setReplaceExisting(replaceExisting), ProgressCallback.NOOP);
    }

    private String read(String name) throws IOException {
        return Files.readString(restoredRoot.resolve(name));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A file source that notes how each backup of a restore was handed to it. */
    private static final class RecordingFiles extends FileSystemBackupSource {

        final List<String> seen = new CopyOnWriteArrayList<>();

        RecordingFiles(Path root, Path restoreTo) {
            super(root);
            restoreTo(restoreTo);
        }

        @Override
        public void restore(RestoreContext ctx, InputStream in) throws Exception {
            seen.add((ctx.getChainIndex() + 1) + " of " + ctx.getChainLength()
                    + ", replaceExisting=" + ctx.isReplaceExisting());
            super.restore(ctx, in);
        }
    }
}
