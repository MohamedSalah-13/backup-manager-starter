package io.github.mohamedsalah13.backupmanager.core.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Secrets in a file of their own that only its owner can read (#19). */
class FileSecretStoreTest {

    @TempDir
    Path temp;

    @Test
    void keepsRemovesAndReadsBackAcrossInstances() throws IOException {
        Path file = temp.resolve("app").resolve("secrets.json");
        FileSecretStore store = new FileSecretStore(file);

        assertThat(store.get("missing")).isEmpty();
        store.remove("missing");
        assertThat(file).doesNotExist();

        store.put("a/password", "first".toCharArray());
        store.put("b/token", "t0ken \"quoted\" \\ and Arabic كلمة".toCharArray());
        store.put("a/password", "second".toCharArray());

        FileSecretStore other = new FileSecretStore(file);
        assertThat(other.get("a/password")).map(String::new).contains("second");
        assertThat(other.get("b/token")).map(String::new).contains("t0ken \"quoted\" \\ and Arabic كلمة");

        other.remove("a/password");
        assertThat(store.get("a/password")).isEmpty();
        assertThat(store.get("b/token")).isPresent();
    }

    @Test
    void leavesNoTemporaryFileBehind() throws IOException {
        FileSecretStore store = new FileSecretStore(temp.resolve("secrets.json"));
        store.put("key", "value".toCharArray());
        store.put("key", "changed".toCharArray());

        try (Stream<Path> files = Files.list(temp)) {
            assertThat(files.map(path -> path.getFileName().toString())).containsExactly("secrets.json");
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void onWindowsOnlyTheOwnerIsInTheAccessList() throws IOException {
        Path file = temp.resolve("secrets.json");
        new FileSecretStore(file).put("key", "value".toCharArray());

        AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
        UserPrincipal owner = view.getOwner();
        List<AclEntry> entries = view.getAcl();

        assertThat(entries).as("access list of %s", file).hasSize(1);
        assertThat(entries.get(0).principal()).isEqualTo(owner);
        assertThat(entries.get(0).type()).isEqualTo(AclEntryType.ALLOW);
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void onPosixOnlyTheOwnerMayReadOrWrite() throws IOException {
        Path file = temp.resolve("secrets.json");
        new FileSecretStore(file).put("key", "value".toCharArray());

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
    }

    @Test
    void aCopyOfTheSecretIsTheCallersToClear() throws IOException {
        FileSecretStore store = new FileSecretStore(temp.resolve("secrets.json"));
        store.put("key", "value".toCharArray());

        char[] read = store.get("key").orElseThrow();
        java.util.Arrays.fill(read, '\0');

        assertThat(store.get("key")).map(String::new).contains("value");
    }
}
