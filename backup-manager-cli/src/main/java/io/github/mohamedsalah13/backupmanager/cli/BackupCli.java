package io.github.mohamedsalah13.backupmanager.cli;

import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.catalog.InMemoryCatalog;
import io.github.mohamedsalah13.backupmanager.core.engine.ListenerDispatcher;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupPhase;
import io.github.mohamedsalah13.backupmanager.core.model.BackupProgress;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import io.github.mohamedsalah13.backupmanager.core.storage.LocalStorageProvider;
import io.github.mohamedsalah13.backupmanager.core.util.Checksums;
import io.github.mohamedsalah13.backupmanager.core.util.FileNames;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import java.io.Console;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Inspects, verifies, extracts and restores a backup from its file alone, on a machine that
 * has neither the application that made it nor its catalog: the manifest beside the file says
 * how to read it, and the password comes from the environment or a prompt.
 *
 * <pre>
 *   java -jar backup-manager-cli-all.jar inspect sales-20260802-143012.sql.gz.enc
 * </pre>
 */
public final class BackupCli {

    static final int OK = 0;
    static final int FAILED = 1;
    static final int USAGE = 2;

    /** The destination a restore reads from: the folder the backup is in, as progress names it. */
    private static final String FOLDER = "the backup folder";

    private static final Set<String> COMMON_VALUES = Set.of("--manifest", "--password-env", "--key-file");
    private static final Set<String> COMMON_FLAGS = Set.of("--verbose");

    private static final String USAGE_TEXT = """
            Usage: java -jar backup-manager-cli-all.jar <command> <backup file> [options]

            Commands:
              inspect <file>               What the backup is: job, date, type, codec, encryption
              verify  <file>               Checks the checksum, then decrypts and decompresses it to the end
              extract <file> [-o <path>]   Writes the decrypted, decompressed content (.sql, .tar, .db, .zip)
              restore <file> --to <target> Restores it, with the backups an incremental one builds on

            Restore targets, by what made the backup:
              files    a folder                 --to D:/restored
              sqlite   a database file          --to D:/restored/app.db
              derby    a database folder        --to D:/restored/appdb
              h2       a JDBC URL               --to jdbc:h2:file:D:/restored/app
              mysql    a JDBC URL and account   --to jdbc:mysql://localhost:3306/sales --db-user root

            Options:
              --manifest <path>        The manifest, when it is not beside the file
              --password-env <name>    The variable holding the password (default BACKUP_PASSWORD)
              --key-file <path>        The raw key, for a backup sealed with one (else BACKUP_KEY, Base64)
              -o, --output <path>      Where extract writes (default: beside the backup)
              --force                  Let extract replace a file that is there
              --type <type>            What made the backup, when no manifest says: files, sqlite, h2, derby, mysql
              --replace                Let restore write over a target that already holds data
              --db-user <name>         The database account a restore connects as
              --db-password-env <name> The variable holding its password (default BACKUP_DB_PASSWORD)
              --verbose                Log what the library does

            A password is never taken on the command line: with no variable set, the tool asks for it.
            Exit codes: 0 done, 1 failed (a damaged backup, a wrong password), 2 used wrongly.
            """;

    private final Map<String, String> environment;
    private final Prompt prompt;
    private final PrintStream out;
    private final PrintStream err;

    /** Reads a secret without echoing it; null when there is nobody to type it. */
    @FunctionalInterface
    interface Prompt {
        char[] readSecret(String label);
    }

    BackupCli(Map<String, String> environment, Prompt prompt, PrintStream out, PrintStream err) {
        this.environment = environment;
        this.prompt = prompt;
        this.out = out;
        this.err = err;
    }

    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--verbose")) {
            System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "info");
            System.setProperty("org.slf4j.simpleLogger.log.io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine", "info");
        }
        Console console = System.console();
        Prompt prompt = console == null ? label -> null : label -> console.readPassword("%s: ", label);
        System.exit(new BackupCli(System.getenv(), prompt, System.out, System.err).run(args));
    }

    int run(String... args) {
        if (args.length == 0) {
            err.print(USAGE_TEXT);
            return USAGE;
        }
        String command = args[0];
        if (command.equals("--help") || command.equals("-h") || command.equals("help")) {
            out.print(USAGE_TEXT);
            return OK;
        }
        if (command.equals("--version")) {
            String version = BackupCli.class.getPackage().getImplementationVersion();
            out.println("backup-manager-cli " + (version != null ? version : "(development build)"));
            return OK;
        }
        List<String> rest = Arrays.asList(args).subList(1, args.length);
        try {
            return switch (command) {
                case "inspect" -> inspect(parse(rest, Set.of(), Set.of()));
                case "verify" -> verify(parse(rest, Set.of(), Set.of()));
                case "extract" -> extract(parse(rest, Set.of("-o", "--output"), Set.of("--force")));
                case "restore" -> restore(parse(rest,
                        Set.of("--to", "--type", "--db-user", "--db-password-env"), Set.of("--replace")));
                default -> throw new UsageException("Unknown command '" + command
                        + "'; the commands are inspect, verify, extract and restore");
            };
        } catch (UsageException e) {
            err.println("Error: " + e.getMessage());
            err.println("Run with --help for the commands and options.");
            return USAGE;
        } catch (Exception e) {
            err.println("Failed: " + describe(e));
            return FAILED;
        }
    }

    private static Arguments parse(List<String> args, Set<String> values, Set<String> flags) {
        Set<String> allValues = new java.util.HashSet<>(COMMON_VALUES);
        allValues.addAll(values);
        Set<String> allFlags = new java.util.HashSet<>(COMMON_FLAGS);
        allFlags.addAll(flags);
        return Arguments.parse(args, allValues, allFlags);
    }

    // ------------------------------------------------------------------ inspect

    private int inspect(Arguments args) throws IOException {
        Artifact artifact = Artifact.open(args.file(), args.value("--manifest"));
        BackupRecord record = artifact.record();
        row("File", artifact.file().getFileName() + " (" + FileNames.humanSize(Files.size(artifact.file())) + ")");
        if (artifact.manifest().isPresent()) {
            row("Manifest", artifact.manifest().get().getFileName().toString());
            row("Job", record.getJobName());
            row("Taken", (record.getStartedAt() != null
                    ? record.getStartedAt().truncatedTo(ChronoUnit.SECONDS).toString() : "-")
                    + " (took " + record.duration().toSeconds() + " s)");
            row("Made by", record.getSourceType());
            row("Type", record.getType() + (record.getBaseRecordId() != null
                    ? ", builds on backup " + record.getBaseRecordId() : ""));
            row("Status", String.valueOf(record.getStatus()));
        } else {
            row("Manifest", "none beside the file, so this is read from its name and first bytes;"
                    + " restore needs --type");
        }
        row("Compression", record.getCompressorId());
        row("Encryption", encryption(artifact));
        if (record.getChecksum() != null) {
            row("Checksum", record.getChecksumAlgorithm() + " " + record.getChecksum());
        }
        if (record.getRawSize() > 0) {
            row("Content", FileNames.humanSize(record.getRawSize()) + " as " + artifact.payloadName());
        } else {
            row("Content", artifact.payloadName());
        }
        if (record.getRestoreTest() != null) {
            row("Restore test", (record.getRestoreTest().passed() ? "passed" : "failed: " + record.getRestoreTest().error())
                    + " at " + record.getRestoreTest().testedAt());
        }
        record.getAttributes().forEach((key, value) -> row("  " + key, value));
        return OK;
    }

    private static String encryption(Artifact artifact) throws IOException {
        if (!artifact.record().isEncrypted()) {
            return "none";
        }
        return artifact.header()
                .map(header -> "AES-256-GCM, format " + header.formatVersion() + ", "
                        + (header.passwordBased()
                        ? "a password (PBKDF2, " + header.iterations() + " iterations)"
                        : "a raw 256-bit key")
                        + ", chunks of " + FileNames.humanSize(header.chunkSize()))
                .orElse("expected, but the file has no encryption header: it is damaged or another file");
    }

    // ------------------------------------------------------------------- verify

    private int verify(Arguments args) throws IOException {
        Artifact artifact = Artifact.open(args.file(), args.value("--manifest"));
        out.println("Verifying " + artifact.file().getFileName());
        if (!checksumHolds(artifact)) {
            return FAILED;
        }
        Encryptor encryptor = new Secrets(environment, prompt)
                .encryptorFor(artifact, args.value("--password-env"), args.value("--key-file"));
        long files = -1;
        CountingInput counted;
        try (Artifact.Payload payload = artifact.openPayload(encryptor)) {
            counted = new CountingInput(payload.content());
            if (artifact.payloadName().toLowerCase(Locale.ROOT).endsWith(".tar")) {
                files = 0;
                TarArchiveInputStream tar = new TarArchiveInputStream(counted);
                TarArchiveEntry entry;
                while ((entry = tar.getNextEntry()) != null) {
                    if (!entry.isDirectory()) {
                        files++;
                    }
                }
            }
            // To the very end, of the content and of what was decrypted: a chunk is
            // authenticated only when it is read.
            counted.transferTo(OutputStream.nullOutputStream());
            payload.drain();
        }
        row("Content", FileNames.humanSize(counted.count) + " decoded to the end"
                + (artifact.record().isEncrypted() ? ", every chunk authenticated" : ""));
        if (files >= 0) {
            row("Archive", files + " file(s)");
        }
        out.println("The backup is intact.");
        return OK;
    }

    /** Compares the file with the checksum in its manifest, which covers exactly the stored bytes. */
    private boolean checksumHolds(Artifact artifact) throws IOException {
        BackupRecord record = artifact.record();
        if (record.getChecksum() == null) {
            row("Checksum", "not checked: no manifest gives one");
            return true;
        }
        String actual = Checksums.ofFile(artifact.file(), record.getChecksumAlgorithm());
        if (!Checksums.matches(record.getChecksum(), actual)) {
            row("Checksum", "DIFFERS from the manifest");
            err.println("Failed: " + artifact.file().getFileName() + " is not the file its manifest describes:"
                    + " it is damaged or was changed. Expected " + record.getChecksumAlgorithm() + " "
                    + record.getChecksum() + " but read " + actual + ". Look for another copy.");
            return false;
        }
        row("Checksum", record.getChecksumAlgorithm() + " matches the manifest");
        return true;
    }

    // ------------------------------------------------------------------ extract

    private int extract(Arguments args) throws IOException {
        Artifact artifact = Artifact.open(args.file(), args.value("--manifest"));
        String given = args.value("--output", "-o");
        Path output = given != null ? Path.of(given).toAbsolutePath().normalize()
                : artifact.file().resolveSibling(artifact.payloadName());
        if (Files.isDirectory(output)) {
            output = output.resolve(artifact.payloadName());
        }
        if (output.equals(artifact.file())) {
            throw new UsageException(artifact.file().getFileName() + " is stored with no compression or"
                    + " encryption, so it is its content already; copy it, or name another file with -o");
        }
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS) && !args.has("--force")) {
            throw new UsageException(output + " exists; pass --force to replace it");
        }
        Path folder = output.getParent();
        if (folder == null || !Files.isDirectory(folder)) {
            throw new UsageException("No folder " + folder + " to write " + output.getFileName() + " into");
        }
        if (!checksumHolds(artifact)) {
            return FAILED;
        }
        Encryptor encryptor = new Secrets(environment, prompt)
                .encryptorFor(artifact, args.value("--password-env"), args.value("--key-file"));

        // Written aside and moved into place at the end, so a backup that fails half-way never
        // leaves a file that looks complete. The file aside is created new, under a name no
        // other file has: a fixed one could be someone's file, a link, or the backup itself.
        Path partial = Files.createTempFile(folder, output.getFileName() + ".", ".part");
        long bytes;
        try {
            try (Artifact.Payload payload = artifact.openPayload(encryptor);
                 OutputStream target = Files.newOutputStream(partial)) {
                bytes = payload.content().transferTo(target);
                payload.drain();
            }
            Files.move(partial, output, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial);
        }
        out.println("Wrote " + output + " (" + FileNames.humanSize(bytes) + ")");
        String hint = hintFor(artifact.payloadName());
        if (hint != null) {
            out.println(hint);
        }
        if (artifact.record().getType() != null && artifact.record().getType().requiresChain()) {
            out.println("This " + artifact.record().getType().name().toLowerCase(Locale.ROOT) + " backup holds"
                    + " only what changed since the one it builds on; restore replays the whole chain.");
        }
        return OK;
    }

    private static String hintFor(String payloadName) {
        String name = payloadName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".sql")) {
            return "A SQL script: run it with the database's own client, such as mysql < file, or RUNSCRIPT in H2.";
        }
        if (name.endsWith(".tar")) {
            return "A TAR archive: list it with tar -tf, unpack it with tar -xf.";
        }
        if (name.endsWith(".db")) {
            return "A SQLite database: open it with sqlite3 or any SQLite tool.";
        }
        if (name.endsWith(".zip")) {
            return "A ZIP archive of an H2 database's files: unzip it into the database's folder while nothing"
                    + " has the database open.";
        }
        return null;
    }

    // ------------------------------------------------------------------ restore

    private int restore(Arguments args) throws Exception {
        Artifact artifact = Artifact.open(args.file(), args.value("--manifest"));
        String to = args.value("--to");
        if (to == null || to.isBlank()) {
            throw new UsageException("Say where to restore with --to");
        }
        BackupRecord record = artifact.record();
        String given = args.value("--type");
        String recorded = record.getSourceType();
        if (recorded != null && given != null && !recorded.equalsIgnoreCase(given)) {
            throw new UsageException("The manifest says a " + recorded + " source made this backup, not " + given);
        }
        String sourceType = recorded != null ? recorded : given;
        if (sourceType == null) {
            throw new UsageException("No manifest says what made this backup; name it with --type, one of "
                    + RestoreTarget.TYPES);
        }

        List<Artifact> chain = artifact.chain();
        Secrets secrets = new Secrets(environment, prompt);
        RestoreTarget target = RestoreTarget.of(sourceType, to, record.getAttributes().get("h2Format"),
                args.value("--db-user"), secrets, args.value("--db-password-env"));
        if (target.existing() != null && !args.has("--replace")) {
            throw new UsageException("Not restoring, because " + target.existing() + ". Restore into a new"
                    + " place, or pass --replace to write over it.");
        }
        // Every link of a chain was sealed with the job's key; one that is encrypted says how.
        Artifact sealed = chain.stream().filter(a -> a.record().isEncrypted()).findFirst().orElse(artifact);
        Encryptor encryptor = secrets.encryptorFor(sealed, args.value("--password-env"), args.value("--key-file"));

        // The library's own restore, over a catalog of just this chain and a destination that is
        // the folder the files are in.
        InMemoryCatalog catalog = new InMemoryCatalog();
        for (Artifact link : chain) {
            link.record().setLocations(List.of(StoredLocation.success(FOLDER,
                    link.file().getFileName().toString(), Files.size(link.file()))));
            catalog.save(link.record());
        }
        String jobName = Objects.requireNonNullElse(record.getJobName(), "restore");
        BackupJob job = BackupJob.builder(jobName)
                .source(target.source())
                .destination(new LocalStorageProvider(FOLDER, artifact.file().getParent(), false))
                .encryptor(encryptor)
                .build();
        Path workRoot = Files.createTempDirectory("backup-manager-cli-");
        try {
            if (chain.size() > 1) {
                out.println("Restoring " + artifact.file().getFileName() + " and the " + (chain.size() - 1)
                        + " backup(s) it builds on, oldest first");
            } else {
                out.println("Restoring " + artifact.file().getFileName());
            }
            new RestoreEngine(catalog, new ListenerDispatcher(), workRoot).restore(job, record,
                    new RestoreEngine.RestoreOptions()
                            .setVerifyChecksum(true)
                            .setReplaceExisting(true)
                            .setTargetOverride(target.override()),
                    new ProgressPrinter(out), null);
        } finally {
            FileNames.deleteQuietly(workRoot);
        }
        out.println("Restored into " + to);
        return OK;
    }

    // ------------------------------------------------------------------ helpers

    private void row(String label, String value) {
        out.printf(Locale.ROOT, "  %-13s %s%n", label, value == null ? "-" : value);
    }

    /** The message worth reading, and the cause underneath it when that adds something. */
    static String describe(Throwable e) {
        String message = e.getMessage() != null && !e.getMessage().isBlank() ? e.getMessage() : e.getClass().getSimpleName();
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        if (root != e && root.getMessage() != null && !message.contains(root.getMessage())) {
            message += " (" + root.getMessage() + ")";
        }
        return message;
    }

    /** Prints each step of a restore once, not every byte count it reports. */
    private static final class ProgressPrinter implements ProgressCallback {

        private final PrintStream out;
        private Object last;

        ProgressPrinter(PrintStream out) {
            this.out = out;
        }

        @Override
        public synchronized void onProgress(BackupProgress progress) {
            if (progress.phase() == BackupPhase.FAILED) {
                return;
            }
            Object step = progress.message() != null
                    ? List.of(progress.phase(), progress.message().step())
                    : List.of(progress.phase(), String.valueOf(progress.detail()));
            if (!step.equals(last) && progress.detail() != null && !progress.detail().isBlank()) {
                last = step;
                out.println("  " + progress.detail());
            }
        }
    }

    /** Counts what passes through, without closing what it wraps any differently. */
    private static final class CountingInput extends FilterInputStream {

        long count;

        CountingInput(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                count++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                count += n;
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            count += skipped;
            return skipped;
        }
    }
}
