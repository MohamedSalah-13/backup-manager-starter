package io.github.mohamedsalah13.backupmanager.cli;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.catalog.BackupManifest;
import io.github.mohamedsalah13.backupmanager.core.compress.ZipCompressor;
import io.github.mohamedsalah13.backupmanager.core.crypto.AesGcmEncryptor;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import io.github.mohamedsalah13.backupmanager.db.file.H2BackupSource;
import io.github.mohamedsalah13.backupmanager.db.file.SqliteBackupSource;
import io.github.mohamedsalah13.backupmanager.db.mysql.MySqlBackupSource;
import io.github.mohamedsalah13.backupmanager.db.mysql.MySqlTestServer;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the tool on backups the library really made, in a folder that has nothing else: no
 * catalog, no job, only the files and their manifests, as on a machine that replaced a lost one.
 */
class BackupCliTest {

    private static final String PASSWORD = "correct horse battery staple";

    @TempDir
    Path temp;

    private final List<BackupManager> managers = new ArrayList<>();
    private final Map<String, String> environment = new HashMap<>();
    private final List<String> asked = new ArrayList<>();
    private char[] typed;

    @AfterEach
    void closeManagers() {
        managers.forEach(BackupManager::close);
    }

    // ------------------------------------------------------------------ inspect and verify

    @Test
    void inspectSaysWhatTheBackupIsWithoutAPassword() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));

        Result result = run("inspect", backup.toString());

        assertThat(result.code).isEqualTo(BackupCli.OK);
        assertThat(result.out)
                .contains("documents")
                .contains("files")
                .contains("FULL")
                .contains("gzip")
                .contains("AES-256-GCM, format 2, a password (PBKDF2")
                .contains("SHA-256")
                .contains(".tar");
        assertThat(asked).isEmpty();
    }

    @Test
    void verifyAuthenticatesEveryChunkWithThePasswordFromTheEnvironment() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        environment.put("BACKUP_PASSWORD", PASSWORD);

        Result result = run("verify", backup.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(result.out)
                .contains("matches the manifest")
                .contains("every chunk authenticated")
                .contains("2 file(s)")
                .contains("The backup is intact.");
    }

    @Test
    void theNameOfThePasswordVariableCanBeChosen() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        environment.put("SALES_BACKUP_PASSWORD", PASSWORD);

        assertThat(run("verify", backup.toString(), "--password-env", "SALES_BACKUP_PASSWORD").code)
                .isEqualTo(BackupCli.OK);
    }

    @Test
    void thePasswordIsAskedForWhenNoVariableHoldsIt() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        typed = PASSWORD.toCharArray();

        Result result = run("verify", backup.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(asked).singleElement().asString().contains(backup.getFileName().toString());
    }

    @Test
    void anEncryptedBackupWithNobodyToTypeThePasswordIsAUsageError() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));

        Result result = run("verify", backup.toString());

        assertThat(result.code).isEqualTo(BackupCli.USAGE);
        assertThat(result.err).contains("is encrypted").contains("BACKUP_PASSWORD");
    }

    @Test
    void aWrongPasswordFails() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        environment.put("BACKUP_PASSWORD", "not the password");

        Result result = run("verify", backup.toString());

        assertThat(result.code).isEqualTo(BackupCli.FAILED);
        assertThat(result.err).startsWith("Failed: ");
        assertThat(result.out).doesNotContain("intact");
    }

    @Test
    void aChangedByteIsCaughtBeforeAnythingIsDecrypted() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        byte[] bytes = Files.readAllBytes(backup);
        bytes[bytes.length / 2] ^= 0x01;
        Files.write(backup, bytes);
        environment.put("BACKUP_PASSWORD", PASSWORD);

        Result result = run("verify", backup.toString());

        assertThat(result.code).isEqualTo(BackupCli.FAILED);
        assertThat(result.out).contains("DIFFERS from the manifest");
        assertThat(result.err).contains("is not the file its manifest describes");
    }

    @Test
    void aBackupSealedWithARawKeyTakesTheKeyFromAFileOrTheEnvironment() throws Exception {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (i * 7 + 3);
        }
        Path backup = filesBackup(BackupJob.builder("documents").encryptor(AesGcmEncryptor.withKey(key)));

        Result withoutKey = run("verify", backup.toString());
        assertThat(withoutKey.code).isEqualTo(BackupCli.USAGE);
        assertThat(withoutKey.err).contains("raw key").contains("BACKUP_KEY");

        Path keyFile = temp.resolve("backup.key");
        Files.write(keyFile, key);
        assertThat(run("verify", backup.toString(), "--key-file", keyFile.toString()).code)
                .isEqualTo(BackupCli.OK);

        environment.put("BACKUP_KEY", Base64.getEncoder().encodeToString(key));
        assertThat(run("verify", backup.toString()).code).isEqualTo(BackupCli.OK);
        assertThat(run("inspect", backup.toString()).out).contains("a raw 256-bit key");
    }

    @Test
    void verifyAndExtractAuthenticateTheChunksAZipReaderLeavesUnread() throws Exception {
        // A ZIP reader stops at the end of its entry and never reads the directory after it.
        // Sized so that directory reaches into the last chunk, that chunk is authenticated only
        // when the decrypted stream is read to its end.
        byte[] zip = zipWhoseDirectoryReachesTheLastChunk(4096);
        Path backup = temp.resolve("orders-20261203-020000.sql.zip.enc");
        try (OutputStream file = Files.newOutputStream(backup);
             OutputStream sealed = AesGcmEncryptor.withPassword(PASSWORD.toCharArray(), 10_000, 4096).encrypt(file)) {
            sealed.write(zip);
        }
        environment.put("BACKUP_PASSWORD", PASSWORD);
        assertThat(run("verify", backup.toString()).code).isEqualTo(BackupCli.OK);

        byte[] bytes = Files.readAllBytes(backup);
        bytes[bytes.length - 1] ^= 0x01;   // the last chunk's tag
        Files.write(backup, bytes);

        Result verify = run("verify", backup.toString());
        assertThat(verify.code).isEqualTo(BackupCli.FAILED);
        assertThat(verify.out).doesNotContain("intact");
        Path output = temp.resolve("orders.sql");
        assertThat(run("extract", backup.toString(), "-o", output.toString()).code).isEqualTo(BackupCli.FAILED);
        assertThat(output).doesNotExist();
    }

    // ------------------------------------------------------------------ extract

    @Test
    void extractWritesTheDecodedArchiveBesideTheBackup() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        environment.put("BACKUP_PASSWORD", PASSWORD);

        Result result = run("extract", backup.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        Path tar = backup.resolveSibling(backup.getFileName().toString().replace(".gz.enc", ""));
        assertThat(tar.getFileName().toString()).endsWith(".tar");
        assertThat(tarEntries(tar)).containsExactlyInAnyOrder("data/a.txt", "data/sub/b.txt");
        assertThat(result.out).contains("Wrote " + tar).contains("tar -xf");
        try (Stream<Path> files = Files.list(backup.getParent())) {
            assertThat(files).noneMatch(file -> file.getFileName().toString().endsWith(".part"));
        }

        Result again = run("extract", backup.toString());
        assertThat(again.code).isEqualTo(BackupCli.USAGE);
        assertThat(again.err).contains("exists").contains("--force");

        Path elsewhere = Files.createDirectories(temp.resolve("out"));
        assertThat(run("extract", backup.toString(), "-o", elsewhere.toString()).code).isEqualTo(BackupCli.OK);
        assertThat(elsewhere.resolve(tar.getFileName())).exists();
        assertThat(run("extract", backup.toString(), "--force").code).isEqualTo(BackupCli.OK);
    }

    @Test
    void aFailedExtractLeavesNoFileThatLooksComplete() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        environment.put("BACKUP_PASSWORD", "not the password");
        Path output = temp.resolve("documents.tar");

        assertThat(run("extract", backup.toString(), "-o", output.toString()).code).isEqualTo(BackupCli.FAILED);
        assertThat(output).doesNotExist();
        try (Stream<Path> files = Files.list(temp)) {
            assertThat(files).noneMatch(file -> file.getFileName().toString().endsWith(".part"));
        }
    }

    @Test
    void extractWritesOverNothingButItsOutput() throws Exception {
        Path stored = filesBackup(BackupJob.builder("documents").noCompression());
        Files.delete(Path.of(BackupManifest.pathFor(stored.toString())));
        // A download not yet renamed: extracting it to its own name less ".part" must read it,
        // not write over it.
        Path backup = Files.move(stored, temp.resolve("documents.tar.part"));
        byte[] original = Files.readAllBytes(backup);
        Path output = temp.resolve("documents.tar");

        Result result = run("extract", backup.toString(), "-o", output.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(backup).hasBinaryContent(original);
        assertThat(output).hasBinaryContent(original);

        Path other = temp.resolve("other.tar");
        Path beside = Files.writeString(temp.resolve("other.tar.part"), "someone else's file");
        assertThat(run("extract", backup.toString(), "-o", other.toString()).code).isEqualTo(BackupCli.OK);
        assertThat(beside).hasContent("someone else's file");
    }

    // ------------------------------------------------------------------ restore

    @Test
    void restoresAFilesBackupIntoANewFolderAndRefusesOneThatHoldsSomething() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        environment.put("BACKUP_PASSWORD", PASSWORD);
        Path target = temp.resolve("restored");

        Result result = run("restore", backup.toString(), "--to", target.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(target.resolve("data/a.txt")).hasContent("first file");
        assertThat(target.resolve("data/sub/b.txt")).hasContent("second file, in a folder");
        assertThat(result.out).contains("Restored into " + target);

        Files.writeString(target.resolve("data/a.txt"), "changed since");
        Result refused = run("restore", backup.toString(), "--to", target.toString());
        assertThat(refused.code).isEqualTo(BackupCli.USAGE);
        assertThat(refused.err).contains("is not empty").contains("--replace");
        assertThat(target.resolve("data/a.txt")).hasContent("changed since");

        assertThat(run("restore", backup.toString(), "--to", target.toString(), "--replace").code)
                .isEqualTo(BackupCli.OK);
        assertThat(target.resolve("data/a.txt")).hasContent("first file");
    }

    @Test
    void restoresASqliteDatabaseIntoANewFile() throws Exception {
        Path database = temp.resolve("app.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE customers (id INTEGER PRIMARY KEY, name TEXT)");
            for (int i = 1; i <= 120; i++) {
                statement.execute("INSERT INTO customers (id, name) VALUES (" + i + ", 'عميل " + i + "')");
            }
        }
        Path backup = backup(BackupJob.builder("shop").source(new SqliteBackupSource(database)), "shop");
        Path target = temp.resolve("restored").resolve("app.db");

        Result result = run("restore", backup.toString(), "--to", target.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(count("jdbc:sqlite:" + target, "SELECT COUNT(*) FROM customers")).isEqualTo(120);
        assertThat(run("restore", backup.toString(), "--to", target.toString()).err).contains("exists");

        Result extract = run("extract", backup.toString(), "-o", temp.resolve("copy.db").toString());
        assertThat(extract.code).isEqualTo(BackupCli.OK);
        assertThat(extract.out).contains("sqlite3");
        assertThat(count("jdbc:sqlite:" + temp.resolve("copy.db"), "SELECT COUNT(*) FROM customers")).isEqualTo(120);
    }

    @Test
    void restoresAnH2DatabaseIntoTheUrlItIsGiven() throws Exception {
        String url = "jdbc:h2:file:" + temp.resolve("orders").toAbsolutePath();
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE orders (id INT PRIMARY KEY, total DECIMAL(10,2))");
            for (int i = 1; i <= 75; i++) {
                statement.execute("INSERT INTO orders VALUES (" + i + ", " + i + ".50)");
            }
        }
        Path backup = backup(BackupJob.builder("orders").source(new H2BackupSource(url, "sa", ""))
                .encryptWithPassword(PASSWORD), "orders");
        environment.put("BACKUP_PASSWORD", PASSWORD);
        String target = "jdbc:h2:file:" + temp.resolve("restored").resolve("orders").toAbsolutePath();

        Result result = run("restore", backup.toString(), "--to", target);

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(count(target, "SELECT COUNT(*) FROM orders")).isEqualTo(75);
        Result refused = run("restore", backup.toString(), "--to", target);
        assertThat(refused.code).isEqualTo(BackupCli.USAGE);
        assertThat(refused.err).contains("orders.mv.db exists");

        assertThat(run("restore", backup.toString(), "--to", temp.resolve("x.db").toString()).err)
                .contains("JDBC URL");
    }

    @Test
    void anIncrementalBackupIsRestoredWithTheChainItBuildsOn() throws Exception {
        Path data = sampleFolder();
        BackupManager manager = manager(BackupJob.builder("documents")
                .source(new FileSystemBackupSource(data))
                .encryptWithPassword(PASSWORD), "documents");
        assertThat(manager.backupNow("documents", BackupType.FULL, null).getStatus()).isEqualTo(BackupStatus.SUCCESS);
        Thread.sleep(1100);
        Files.writeString(data.resolve("a.txt"), "first file, edited");
        Files.writeString(data.resolve("c.txt"), "a third file");
        BackupRecord incremental = manager.backupNow("documents", BackupType.INCREMENTAL, null);
        assertThat(incremental.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        assertThat(incremental.getBaseRecordId()).isNotNull();
        Path backup = artifactNamed(incremental.getFileName());
        environment.put("BACKUP_PASSWORD", PASSWORD);
        Path target = temp.resolve("restored");

        Result result = run("restore", backup.toString(), "--to", target.toString());

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(result.out).contains("and the 1 backup(s) it builds on");
        // Every file as it was last backed up: one edited since the full backup, one only the
        // full backup holds, and one the incremental added.
        assertThat(target.resolve("data/a.txt")).hasContent("first file, edited");
        assertThat(target.resolve("data/sub/b.txt")).hasContent("second file, in a folder");
        assertThat(target.resolve("data/c.txt")).hasContent("a third file");
        assertThat(run("inspect", backup.toString()).out).contains("INCREMENTAL, builds on backup");

        // Without the full backup beside it, the chain cannot be replayed.
        BackupRecord full = manager.history("documents").stream()
                .filter(r -> r.getType() == BackupType.FULL).findFirst().orElseThrow();
        Path fullFile = artifactNamed(full.getFileName());
        Files.delete(Path.of(BackupManifest.pathFor(fullFile.toString())));
        Result broken = run("restore", backup.toString(), "--to", temp.resolve("again").toString());
        assertThat(broken.code).isEqualTo(BackupCli.FAILED);
        assertThat(broken.err).contains("Put the whole chain");
    }

    // ------------------------------------------------------------------ without a manifest

    @Test
    void aBackupWithoutItsManifestIsReadFromItsNameAndFirstBytes() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents").encryptWithPassword(PASSWORD));
        Files.delete(Path.of(BackupManifest.pathFor(backup.toString())));
        environment.put("BACKUP_PASSWORD", PASSWORD);

        Result inspect = run("inspect", backup.toString());
        assertThat(inspect.code).isEqualTo(BackupCli.OK);
        assertThat(inspect.out).contains("none beside the file").contains("gzip").contains("AES-256-GCM");

        Result verify = run("verify", backup.toString());
        assertThat(verify.code).as(verify.err).isEqualTo(BackupCli.OK);
        assertThat(verify.out).contains("not checked").contains("2 file(s)");

        Path target = temp.resolve("restored");
        Result untyped = run("restore", backup.toString(), "--to", target.toString());
        assertThat(untyped.code).isEqualTo(BackupCli.USAGE);
        assertThat(untyped.err).contains("--type");

        Result typed = run("restore", backup.toString(), "--to", target.toString(), "--type", "files");
        assertThat(typed.code).as(typed.err).isEqualTo(BackupCli.OK);
        assertThat(target.resolve("data/a.txt")).hasContent("first file");
    }

    @Test
    void aTypeThatContradictsTheManifestIsRefused() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents"));

        Result result = run("restore", backup.toString(), "--to", temp.resolve("x").toString(), "--type", "sqlite");

        assertThat(result.code).isEqualTo(BackupCli.USAGE);
        assertThat(result.err).contains("files source made this backup");
    }

    @Test
    void theManifestCanBeGivenInPlaceOfTheFile() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents"));

        Result result = run("verify", BackupManifest.pathFor(backup.toString()));

        assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
        assertThat(result.out).contains("Verifying " + backup.getFileName());
    }

    @Test
    void theCodecIsReadFromTheNameOnlyWhenAPayloadExtensionComesBeforeIt() {
        assertThat(Artifact.codecFromName("sales-20260802-143012.sql.gz.enc")).isEqualTo("gzip");
        assertThat(Artifact.codecFromName("docs-20260802-143012.tar.bz2")).isEqualTo("bzip2");
        assertThat(Artifact.codecFromName("orders-20260802-143012.sql.zip")).isEqualTo("zip");
        assertThat(Artifact.codecFromName("orders-20260802-143012.zip")).isEqualTo("none");
        assertThat(Artifact.codecFromName("shop-20260802-143012.db")).isEqualTo("none");
        assertThat(Artifact.codecFromName("shop-20260802-143012.db.enc")).isEqualTo("none");
        assertThat(Artifact.codecFromName("noextension")).isEqualTo("none");
    }

    // ------------------------------------------------------------------ the command line

    @Test
    void aSecretIsNeverTakenFromTheCommandLine() throws Exception {
        Path backup = filesBackup(BackupJob.builder("documents"));

        for (List<String> args : List.of(
                List.of("verify", backup.toString(), "--password", PASSWORD),
                List.of("verify", backup.toString(), "--password=" + PASSWORD),
                List.of("verify", backup.toString(), "-p", PASSWORD),
                List.of("restore", backup.toString(), "--to", "x", "--db-password", PASSWORD),
                List.of("verify", backup.toString(), "--key", "AAAA"))) {
            Result result = run(args.toArray(String[]::new));
            assertThat(result.code).as(args.toString()).isEqualTo(BackupCli.USAGE);
            assertThat(result.err).contains("process list");
        }
    }

    @Test
    void helpVersionAndMistakes() {
        assertThat(run("--help").out).contains("inspect").contains("restore").contains("Exit codes");
        assertThat(run("--version").out).startsWith("backup-manager-cli");
        assertThat(run().code).isEqualTo(BackupCli.USAGE);
        assertThat(run("unpack", "x").err).contains("Unknown command 'unpack'");
        assertThat(run("inspect").code).isEqualTo(BackupCli.USAGE);
        assertThat(run("inspect", temp.resolve("missing.tar.gz").toString()).err).contains("No backup file");
        assertThat(run("inspect", "a", "b").code).isEqualTo(BackupCli.USAGE);
        assertThat(run("extract", "a", "--nonsense").err).contains("--nonsense");
    }

    // ------------------------------------------------------------------ MySQL

    @Test
    void restoresAMySqlBackupIntoADatabaseThatDoesNotExistYet() throws Exception {
        MySqlTestServer.Server server = MySqlTestServer.require();
        String source = server.createDatabase();
        String target = "bm_test_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try {
            try (Connection connection = server.connect(source);
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE invoices (id INT PRIMARY KEY, customer VARCHAR(100))"
                        + " CHARACTER SET utf8mb4");
                for (int i = 1; i <= 40; i++) {
                    statement.execute("INSERT INTO invoices VALUES (" + i + ", 'عميل " + i + "')");
                }
            }
            Path backup = backup(BackupJob.builder("sales").source(new MySqlBackupSource(server.config(source)))
                    .encryptWithPassword(PASSWORD), "sales");
            environment.put("BACKUP_PASSWORD", PASSWORD);
            environment.put("BACKUP_DB_PASSWORD", server.password());
            String url = "jdbc:mysql://" + server.host() + ":" + server.port() + "/" + target
                    + "?useSSL=false&allowPublicKeyRetrieval=true";

            Result noUser = run("restore", backup.toString(), "--to", url);
            assertThat(noUser.code).isEqualTo(BackupCli.USAGE);
            assertThat(noUser.err).contains("--db-user");

            Result result = run("restore", backup.toString(), "--to", url, "--db-user", server.user());
            assertThat(result.code).as(result.err).isEqualTo(BackupCli.OK);
            try (Connection connection = server.connect(target);
                 Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT COUNT(*), MAX(customer) FROM invoices")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt(1)).isEqualTo(40);
                assertThat(rs.getString(2)).startsWith("عميل");
            }

            Result refused = run("restore", backup.toString(), "--to", url, "--db-user", server.user());
            assertThat(refused.code).isEqualTo(BackupCli.USAGE);
            assertThat(refused.err).contains("has 1 table(s)").contains("--replace");
        } finally {
            server.dropDatabase(source);
            server.dropDatabase(target);
        }
    }

    // ------------------------------------------------------------------ helpers

    private Path sampleFolder() throws Exception {
        Path data = temp.resolve("data");
        if (!Files.exists(data)) {
            Files.createDirectories(data.resolve("sub"));
            Files.writeString(data.resolve("a.txt"), "first file");
            Files.writeString(data.resolve("sub/b.txt"), "second file, in a folder");
        }
        return data;
    }

    /** A full backup of two files by the job "documents", made by the library with the settings given. */
    private Path filesBackup(BackupJob.Builder job) throws Exception {
        return backup(job.source(new FileSystemBackupSource(sampleFolder())), "documents");
    }

    private Path backup(BackupJob.Builder job, String name) throws Exception {
        BackupRecord record = manager(job, name).backupNow(name);
        assertThat(record.getStatus()).as(record.getErrorMessage()).isEqualTo(BackupStatus.SUCCESS);
        return artifactNamed(record.getFileName());
    }

    private BackupManager manager(BackupJob.Builder job, String name) {
        BackupManager manager = BackupManager.builder()
                .storageRoot(temp.resolve("app-" + name))
                .job(job.destination(new LocalStorageProvider("disk", temp.resolve("backups"))).build())
                .build();
        managers.add(manager);
        return manager;
    }

    private Path artifactNamed(String fileName) throws Exception {
        try (Stream<Path> files = Files.walk(temp.resolve("backups"))) {
            return files.filter(file -> file.getFileName().toString().equals(fileName)).findFirst().orElseThrow();
        }
    }

    /**
     * A ZIP of random bytes whose central directory begins before its last {@code chunkSize}
     * boundary, so the chunk after that boundary holds only directory bytes.
     */
    private static byte[] zipWhoseDirectoryReachesTheLastChunk(int chunkSize) throws IOException {
        Random random = new Random(18);
        for (int size = 3 * chunkSize; ; size += 7) {
            byte[] content = new byte[size];
            random.nextBytes(content);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (OutputStream zip = new ZipCompressor().compress(out)) {
                zip.write(content);
            }
            byte[] bytes = out.toByteArray();
            int directory = bytes.length - 4;
            while (!(bytes[directory] == 'P' && bytes[directory + 1] == 'K'
                    && bytes[directory + 2] == 1 && bytes[directory + 3] == 2)) {
                directory--;
            }
            int lastChunk = bytes.length / chunkSize * chunkSize;
            if (lastChunk > directory + 16 && lastChunk < bytes.length) {
                return bytes;
            }
        }
    }

    private static List<String> tarEntries(Path tar) throws Exception {
        List<String> names = new ArrayList<>();
        try (InputStream in = Files.newInputStream(tar);
             TarArchiveInputStream archive = new TarArchiveInputStream(in)) {
            TarArchiveEntry entry;
            while ((entry = archive.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    names.add(entry.getName());
                }
            }
        }
        return names;
    }

    private static long count(String url, String sql) throws SQLException {
        try (Connection connection = url.startsWith("jdbc:h2:")
                ? DriverManager.getConnection(url, "sa", "")
                : DriverManager.getConnection(url);
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : -1;
        }
    }

    private Result run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        BackupCli.Prompt prompt = label -> {
            asked.add(label);
            return typed == null ? null : typed.clone();
        };
        int code = new BackupCli(environment, prompt,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)).run(args);
        return new Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private record Result(int code, String out, String err) {
    }
}
