package io.github.mohamedsalah13.backupmanager.core.storage;

import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** The connection test writes, reads back and deletes a file, and says which step failed (#19). */
class StorageCheckTest {

    @TempDir
    Path temp;

    @Test
    void aWritableFolderPassesAndKeepsNothingOfTheTest() throws IOException {
        Path folder = temp.resolve("backups");
        StorageCheck.Result result = StorageCheck.run(new LocalStorageProvider("disk", folder));

        assertThat(result.ok()).as("%s", result).isTrue();
        assertThat(result.failedStep()).isNull();
        assertThat(result.availableSpace()).isPositive();
        assertThat(result.took()).isPositive();
        assertThat(filesIn(folder)).isEmpty();
    }

    @Test
    void aFolderThatIsAFileFailsToConnect() throws IOException {
        Path notAFolder = Files.writeString(temp.resolve("backups"), "a file");

        StorageCheck.Result result = StorageCheck.run(new LocalStorageProvider("disk", notAFolder));

        assertThat(result.ok()).isFalse();
        assertThat(result.failedStep()).isEqualTo(StorageCheck.Step.CONNECT);
        assertThat(result.error()).contains("not a directory");
    }

    @Test
    void aDestinationThatRefusesTheFileFailsToWrite() {
        StorageProvider refusing = new Wrapped(new LocalStorageProvider("disk", temp.resolve("backups"))) {
            @Override
            public String store(Path localFile, String remotePath, ProgressCallback progress) throws IOException {
                throw new IOException("Quota exceeded");
            }
        };

        StorageCheck.Result result = StorageCheck.run(refusing);

        assertThat(result.failedStep()).isEqualTo(StorageCheck.Step.WRITE);
        assertThat(result.error()).isEqualTo("Quota exceeded");
    }

    @Test
    void aFileThatComesBackDifferentFailsToReadAndIsStillDeleted() throws IOException {
        Path folder = temp.resolve("backups");
        StorageProvider garbling = new Wrapped(new LocalStorageProvider("disk", folder)) {
            @Override
            public void fetch(String remotePath, Path localTarget, ProgressCallback progress) throws IOException {
                super.fetch(remotePath, localTarget, progress);
                Files.writeString(localTarget, "something else");
            }
        };

        StorageCheck.Result result = StorageCheck.run(garbling);

        assertThat(result.failedStep()).isEqualTo(StorageCheck.Step.READ);
        assertThat(result.error()).contains("not the one written");
        assertThat(filesIn(folder)).isEmpty();
    }

    @Test
    void aFileStillThereAfterItsDeletionFailsToDelete() {
        StorageProvider keeping = new Wrapped(new LocalStorageProvider("disk", temp.resolve("backups"))) {
            @Override
            public void delete(String remotePath) {
                // Says yes and does nothing.
            }
        };

        StorageCheck.Result result = StorageCheck.run(keeping);

        assertThat(result.failedStep()).isEqualTo(StorageCheck.Step.DELETE);
        assertThat(result.error()).contains("still there");
    }

    private static List<Path> filesIn(Path folder) throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.toList();
        }
    }

    /** Passes everything to a real destination; a test overrides the step it breaks. */
    private static class Wrapped implements StorageProvider {

        private final StorageProvider real;

        Wrapped(StorageProvider real) {
            this.real = real;
        }

        @Override
        public String name() {
            return real.name();
        }

        @Override
        public void init() throws IOException {
            real.init();
        }

        @Override
        public String store(Path localFile, String remotePath, ProgressCallback progress) throws IOException {
            return real.store(localFile, remotePath, progress);
        }

        @Override
        public void fetch(String remotePath, Path localTarget, ProgressCallback progress) throws IOException {
            real.fetch(remotePath, localTarget, progress);
        }

        @Override
        public boolean exists(String remotePath) throws IOException {
            return real.exists(remotePath);
        }

        @Override
        public void delete(String remotePath) throws IOException {
            real.delete(remotePath);
        }

        @Override
        public List<RemoteEntry> list(String prefix) throws IOException {
            return real.list(prefix);
        }

        @Override
        public long availableSpace() {
            return real.availableSpace();
        }
    }
}
