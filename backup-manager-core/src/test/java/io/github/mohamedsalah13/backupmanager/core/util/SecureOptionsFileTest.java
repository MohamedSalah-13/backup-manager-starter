package io.github.mohamedsalah13.backupmanager.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The file that hands a database password to mysqldump: nobody but its owner may read it. */
class SecureOptionsFileTest {

    private static final String CONTENT = "[client]\nuser=\"app\"\npassword=\"secret\"\n";

    @TempDir
    Path temp;

    @Test
    void holdsExactlyWhatWasWritten() throws IOException {
        Path file = ProcessRunner.writeSecureOptionsFile(temp, "client.cnf", CONTENT);

        assertThat(Files.readString(file, StandardCharsets.UTF_8)).isEqualTo(CONTENT);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void onWindowsOnlyTheOwnerIsInTheAccessList() throws IOException {
        // A folder such as C:\ProgramData lets every local user read what is created in it,
        // unless the file's own access list says otherwise.
        Path file = ProcessRunner.writeSecureOptionsFile(temp, "client.cnf", CONTENT);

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
        Path file = ProcessRunner.writeSecureOptionsFile(temp, "client.cnf", CONTENT);

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file))).isEqualTo("rw-------");
    }

    @Test
    void neverWritesIntoAFileThatAlreadyExists() throws IOException {
        // Something planted under that name, a link elsewhere for one, must not receive the password.
        Path planted = Files.writeString(temp.resolve("client.cnf"), "planted");

        assertThatThrownBy(() -> ProcessRunner.writeSecureOptionsFile(temp, "client.cnf", CONTENT))
                .isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(planted)).isEqualTo("planted");
    }
}
