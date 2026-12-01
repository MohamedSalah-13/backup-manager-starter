package io.github.mohamedsalah13.backupmanager.core.source;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource.ATTR_INCOMPLETE;
import static io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource.ATTR_INCOMPLETE_COUNT;
import static io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource.ATTR_LIST_TRUNCATED;
import static io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource.ATTR_SKIPPED;
import static io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource.ATTR_SKIPPED_COUNT;
import static io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource.MAX_LISTED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Files that cannot be read cleanly: locked by another program, or changing while the
 * backup reads them. One of them must never cost the run every other file.
 */
class FileSystemBackupSourceTest {

    @TempDir
    Path temp;

    private Path sourceDir;
    private Path restoreTarget;
    private BackupManager manager;
    private String customers;

    @BeforeEach
    void setUp() throws IOException {
        sourceDir = Files.createDirectories(temp.resolve("source"));
        restoreTarget = temp.resolve("restored");
        customers = "customer data\n".repeat(300);
        Files.writeString(sourceDir.resolve("invoices.txt"), "invoice data\n".repeat(500));
        Files.writeString(sourceDir.resolve("customers.txt"), customers);
        Files.createDirectories(sourceDir.resolve("nested"));
        Files.writeString(sourceDir.resolve("nested/notes.txt"), "nested note");
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.close();
        }
    }

    private BackupManager managerWith(FileSystemBackupSource source) throws IOException {
        manager = BackupManager.builder()
                .storageRoot(Files.createDirectories(temp.resolve("manager")))
                .job(BackupJob.builder("files")
                        .source(source.restoreTo(restoreTarget))
                        .destination(new LocalStorageProvider("disk", temp.resolve("backups")))
                        // A failing run would otherwise wait out its retry delay.
                        .maxRetries(0)
                        .build())
                .build();
        return manager;
    }

    private Path restored(String relative) {
        return restoreTarget.resolve("source").resolve(relative);
    }

    private void assertTheOtherFilesWereRestored() throws IOException {
        assertThat(Files.readString(restored("invoices.txt"))).isEqualTo("invoice data\n".repeat(500));
        assertThat(Files.readString(restored("nested/notes.txt"))).isEqualTo("nested note");
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void aFileLockedByAnotherHandleDoesNotFailTheRun() throws IOException {
        // What a spreadsheet or a desktop database does to its file while it is open:
        // on Windows the lock is mandatory, so the file opens but cannot be read.
        Path locked = sourceDir.resolve("open-elsewhere.xlsx");
        Files.writeString(locked, "spreadsheet ".repeat(1000));
        managerWith(new FileSystemBackupSource(sourceDir));

        BackupRecord record;
        try (FileChannel channel = FileChannel.open(locked, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock()) {
            record = manager.backupNow("files");
        }

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes()).containsEntry(ATTR_SKIPPED_COUNT, "1");
        assertThat(record.getAttributes().get(ATTR_SKIPPED)).contains("source/open-elsewhere.xlsx");

        manager.restore(record.getId());
        assertTheOtherFilesWereRestored();
        // Skipped, not archived as garbage that a restore would write over the real file.
        assertThat(restored("open-elsewhere.xlsx")).doesNotExist();
    }

    @Test
    void aFileThatCannotBeOpenedIsLeftOutAndReported() throws IOException {
        managerWith(new ScriptedSource(sourceDir).when("customers.txt", file -> {
            throw new AccessDeniedException(file.toString());
        }));

        BackupRecord record = manager.backupNow("files");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes())
                .containsEntry(ATTR_SKIPPED_COUNT, "1")
                .containsEntry(ATTR_SKIPPED, "source/customers.txt")
                .containsEntry("fileCount", "2")
                .doesNotContainKey(ATTR_INCOMPLETE);

        manager.restore(record.getId());
        assertTheOtherFilesWereRestored();
        assertThat(restored("customers.txt")).doesNotExist();
    }

    @Test
    void aFileThatOpensButCannotBeReadIsLeftOutNotArchivedAsZeros() throws IOException {
        managerWith(new ScriptedSource(sourceDir).when("customers.txt", file -> new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("another process has locked a portion of the file");
            }
        }));

        BackupRecord record = manager.backupNow("files");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes())
                .containsEntry(ATTR_SKIPPED, "source/customers.txt")
                .doesNotContainKey(ATTR_INCOMPLETE);

        manager.restore(record.getId());
        assertTheOtherFilesWereRestored();
        assertThat(restored("customers.txt")).doesNotExist();
    }

    @Test
    void aFileThatShrinksWhileBeingReadIsPaddedAndReported() throws IOException {
        byte[] original = customers.getBytes(StandardCharsets.UTF_8);
        int half = original.length / 2;
        managerWith(new ScriptedSource(sourceDir)
                .when("customers.txt", file -> new ByteArrayInputStream(original, 0, half)));

        BackupRecord record = manager.backupNow("files");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes())
                .containsEntry(ATTR_INCOMPLETE_COUNT, "1")
                .containsEntry(ATTR_INCOMPLETE, "source/customers.txt")
                .doesNotContainKey(ATTR_SKIPPED);

        manager.restore(record.getId());
        // The entry keeps the size its header promised, so the entries after it still line up.
        assertTheOtherFilesWereRestored();
        byte[] restoredBytes = Files.readAllBytes(restored("customers.txt"));
        assertThat(restoredBytes).hasSize(original.length);
        assertThat(Arrays.copyOf(restoredBytes, half)).isEqualTo(Arrays.copyOf(original, half));
        assertThat(Arrays.copyOfRange(restoredBytes, half, restoredBytes.length))
                .containsOnly((byte) 0);
    }

    @Test
    void aFileThatGrowsWhileBeingReadIsCutAtItsListedSize() throws IOException {
        managerWith(new ScriptedSource(sourceDir).when("customers.txt", file -> new SequenceInputStream(
                Files.newInputStream(file),
                new ByteArrayInputStream("appended while reading".getBytes(StandardCharsets.UTF_8)))));

        BackupRecord record = manager.backupNow("files");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes())
                .doesNotContainKey(ATTR_INCOMPLETE)
                .doesNotContainKey(ATTR_SKIPPED);

        manager.restore(record.getId());
        assertTheOtherFilesWereRestored();
        assertThat(Files.readString(restored("customers.txt"))).isEqualTo(customers);
    }

    @Test
    void aReadErrorPartWayThroughALargeFileKeepsTheRestOfTheArchiveReadable() throws IOException {
        // Larger than the first block, so the failure lands after the entry has begun.
        byte[] content = new byte[300_000];
        for (int i = 0; i < content.length; i++) {
            content[i] = (byte) (i % 251 + 1);
        }
        Files.write(sourceDir.resolve("big.bin"), content);
        int readable = 150_000;
        managerWith(new ScriptedSource(sourceDir)
                .when("big.bin", file -> failingAfter(Files.newInputStream(file), readable)));

        BackupRecord record = manager.backupNow("files");

        assertThat(record.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(record.getAttributes()).containsEntry(ATTR_INCOMPLETE, "source/big.bin");

        manager.restore(record.getId());
        assertTheOtherFilesWereRestored();
        assertThat(Files.readString(restored("customers.txt"))).isEqualTo(customers);
        byte[] restoredBytes = Files.readAllBytes(restored("big.bin"));
        assertThat(restoredBytes).hasSize(content.length);
        assertThat(Arrays.copyOf(restoredBytes, readable)).isEqualTo(Arrays.copyOf(content, readable));
        assertThat(Arrays.copyOfRange(restoredBytes, readable, restoredBytes.length))
                .containsOnly((byte) 0);
    }

    @Test
    void aSkippedFileIsTakenByTheNextIncrementalRun() throws IOException {
        ScriptedSource source = new ScriptedSource(sourceDir).when("customers.txt", file -> {
            throw new AccessDeniedException(file.toString());
        });
        managerWith(source);

        BackupRecord full = manager.backupNow("files", BackupType.FULL, null);
        assertThat(full.getAttributes()).containsEntry(ATTR_SKIPPED_COUNT, "1");
        sleep(1100);
        source.heal("customers.txt");

        BackupRecord incremental = manager.backupNow("files", BackupType.INCREMENTAL, null);

        // Nothing was modified since the full backup; customers.txt is here because it was owed.
        assertThat(incremental.getAttributes())
                .containsEntry("fileCount", "1")
                .doesNotContainKey(ATTR_SKIPPED);

        manager.restore(incremental.getId());
        assertTheOtherFilesWereRestored();
        assertThat(Files.readString(restored("customers.txt"))).isEqualTo(customers);
    }

    @Test
    void aFileStillLockedIsCarriedForwardToTheRunAfter() throws IOException {
        ScriptedSource source = new ScriptedSource(sourceDir).when("customers.txt", file -> {
            throw new AccessDeniedException(file.toString());
        });
        managerWith(source);

        manager.backupNow("files", BackupType.FULL, null);
        sleep(1100);
        BackupRecord stillLocked = manager.backupNow("files", BackupType.INCREMENTAL, null);
        assertThat(stillLocked.getAttributes())
                .containsEntry(ATTR_SKIPPED, "source/customers.txt")
                .containsEntry("fileCount", "0");
        sleep(1100);
        source.heal("customers.txt");

        BackupRecord unlocked = manager.backupNow("files", BackupType.INCREMENTAL, null);

        assertThat(unlocked.getAttributes()).containsEntry("fileCount", "1");
        manager.restore(unlocked.getId());
        assertThat(Files.readString(restored("customers.txt"))).isEqualTo(customers);
    }

    @Test
    void tooManySkippedFilesToListMakesTheNextRunTakeEverything() throws IOException {
        int many = MAX_LISTED + 1;
        ScriptedSource source = new ScriptedSource(sourceDir);
        Path bulk = Files.createDirectories(sourceDir.resolve("bulk"));
        for (int i = 0; i < many; i++) {
            String name = "locked-" + i + ".dat";
            Files.writeString(bulk.resolve(name), "x");
            source.when(name, file -> {
                throw new AccessDeniedException(file.toString());
            });
        }
        managerWith(source);

        BackupRecord full = manager.backupNow("files", BackupType.FULL, null);

        assertThat(full.getAttributes())
                .containsEntry(ATTR_SKIPPED_COUNT, String.valueOf(many))
                .containsEntry(ATTR_LIST_TRUNCATED, "true");
        assertThat(full.getAttributes().get(ATTR_SKIPPED).split("\n")).hasSize(MAX_LISTED);
        sleep(1100);
        source.healAll();

        BackupRecord incremental = manager.backupNow("files", BackupType.INCREMENTAL, null);

        // The one name that did not fit cannot be singled out, so nothing is left to chance.
        assertThat(incremental.getAttributes()).containsEntry("fileCount", String.valueOf(many + 3));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Delivers {@code readable} bytes and then fails, like a bad sector or a lock further in. */
    private static InputStream failingAfter(InputStream in, int readable) {
        return new FilterInputStream(in) {
            private int remaining = readable;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (remaining <= 0) {
                    throw new IOException("simulated read error");
                }
                int read = super.read(b, off, Math.min(len, remaining));
                if (read > 0) {
                    remaining -= read;
                }
                return read;
            }
        };
    }

    /** A source whose files misbehave on demand, with no second process needed to lock them. */
    private static final class ScriptedSource extends FileSystemBackupSource {

        interface Opener {
            InputStream open(Path file) throws IOException;
        }

        private final Map<String, Opener> behaviours = new ConcurrentHashMap<>();

        ScriptedSource(Path root) {
            super(root);
        }

        ScriptedSource when(String fileName, Opener opener) {
            behaviours.put(fileName, opener);
            return this;
        }

        void heal(String fileName) {
            behaviours.remove(fileName);
        }

        void healAll() {
            behaviours.clear();
        }

        @Override
        protected InputStream openForReading(Path file) throws IOException {
            Opener opener = behaviours.get(file.getFileName().toString());
            return opener != null ? opener.open(file) : super.openForReading(file);
        }
    }
}
