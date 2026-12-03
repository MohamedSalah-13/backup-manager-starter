package io.github.mohamedsalah13.backupmanager.cli;

import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.catalog.BackupManifest;
import io.github.mohamedsalah13.backupmanager.core.compress.Compressors;
import io.github.mohamedsalah13.backupmanager.core.crypto.AesGcmEncryptor;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * A backup file and what is known about it: the record in the manifest stored beside it, or,
 * without one, what its name and its first bytes say.
 */
final class Artifact {

    /** Compression suffixes, as {@code Compressor.extension()} writes them, to codec ids. */
    private static final Map<String, String> CODECS = Map.of("gz", "gzip", "bz2", "bzip2", "zip", "zip");

    private final Path file;
    private final BackupRecord record;
    private final Path manifest;

    private Artifact(Path file, BackupRecord record, Path manifest) {
        this.file = file;
        this.record = record;
        this.manifest = manifest;
    }

    /**
     * @param given        the backup file, or its manifest
     * @param manifestPath a manifest kept somewhere else, or null to look beside the file
     */
    static Artifact open(String given, String manifestPath) throws IOException {
        Path file = Path.of(given).toAbsolutePath().normalize();
        if (BackupManifest.isManifest(file.getFileName().toString())) {
            file = Path.of(BackupManifest.artifactPathOf(file.toString()));
        }
        if (!Files.isRegularFile(file)) {
            throw new UsageException("No backup file at " + file);
        }
        Path manifest = manifestPath != null
                ? Path.of(manifestPath).toAbsolutePath().normalize()
                : Path.of(BackupManifest.pathFor(file.toString()));
        if (Files.isRegularFile(manifest)) {
            return new Artifact(file, BackupManifest.read(manifest), manifest);
        }
        if (manifestPath != null) {
            throw new UsageException("No manifest at " + manifest);
        }
        return new Artifact(file, fromNameAndHeader(file), null);
    }

    /**
     * What can be told without a manifest: the codec from the name, whether it is encrypted from
     * the header. A backup with no manifest is taken to be a full one with no checksum to check.
     */
    private static BackupRecord fromNameAndHeader(Path file) throws IOException {
        String name = file.getFileName().toString();
        BackupRecord record = new BackupRecord();
        record.setFileName(name);
        record.setType(BackupType.FULL);
        record.setStatus(BackupStatus.SUCCESS);
        record.setStoredSize(Files.size(file));
        record.setChecksum(null);
        record.setEncrypted(header(file).isPresent());
        record.setCompressorId(codecFromName(name));
        return record;
    }

    /**
     * The codec a name's suffix stands for. A suffix is a codec's only when another one comes
     * before it: {@code orders.sql.zip} is a zipped script, {@code orders.zip} an H2 archive
     * stored as it is.
     */
    static String codecFromName(String name) {
        String rest = name.toLowerCase(Locale.ROOT);
        if (rest.endsWith(".enc")) {
            rest = rest.substring(0, rest.length() - 4);
        }
        int last = rest.lastIndexOf('.');
        if (last < 0) {
            return "none";
        }
        String codec = CODECS.get(rest.substring(last + 1));
        boolean payloadBefore = rest.lastIndexOf('.', last - 1) >= 0;
        return codec != null && payloadBefore ? codec : "none";
    }

    /** The name the decoded payload takes: without the encryption and codec suffixes. */
    String payloadName() {
        String name = file.getFileName().toString();
        if (name.toLowerCase(Locale.ROOT).endsWith(".enc")) {
            name = name.substring(0, name.length() - 4);
        }
        String codec = record.getCompressorId();
        if (codec != null && !"none".equalsIgnoreCase(codec)) {
            String suffix = Compressors.byId(codec).extension();
            if (!suffix.isEmpty() && name.toLowerCase(Locale.ROOT).endsWith(suffix.toLowerCase(Locale.ROOT))) {
                name = name.substring(0, name.length() - suffix.length());
            }
        }
        return name;
    }

    /** The encryption header at the start of a file, or empty when it is not encrypted by this library. */
    static Optional<AesGcmEncryptor.Header> header(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return AesGcmEncryptor.readHeader(in);
        }
    }

    Optional<AesGcmEncryptor.Header> header() throws IOException {
        return header(file);
    }

    /**
     * The payload, decrypted and decompressed. Every chunk is authenticated as it is read, so a
     * wrong key or a changed byte fails the read.
     */
    Payload openPayload(Encryptor encryptor) throws IOException {
        InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16);
        try {
            InputStream decrypted = record.isEncrypted() ? encryptor.decrypt(in) : in;
            return new Payload(Compressors.byId(record.getCompressorId()).decompress(decrypted), decrypted);
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
    }

    /**
     * The decoded content, and the decrypted stream under it.
     *
     * @param content   what the backup holds, decompressed
     * @param decrypted the stream the codec reads; a codec may stop before its end
     */
    record Payload(InputStream content, InputStream decrypted) implements Closeable {

        /**
         * Reads whatever the codec left of the decrypted stream. A ZIP reader stops at the end
         * of its entry and never reads the directory after it, and a chunk that is never read is
         * never authenticated: only reading to the end checks the last one.
         */
        void drain() throws IOException {
            decrypted.transferTo(OutputStream.nullOutputStream());
        }

        @Override
        public void close() throws IOException {
            content.close();
        }
    }

    /**
     * The backups a restore of this one replays, oldest first: for an incremental or
     * differential backup, the full backup it starts from and every link up to it, found by the
     * manifests in the same folder.
     *
     * @throws BackupException when a link's manifest or file is not in the folder
     */
    List<Artifact> chain() throws IOException {
        Deque<Artifact> chain = new ArrayDeque<>();
        chain.addFirst(this);
        Map<String, Path> manifestsById = null;
        Artifact current = this;
        while (current.record.getType() != null && current.record.getType().requiresChain()) {
            String baseId = current.record.getBaseRecordId();
            if (baseId == null) {
                throw new BackupException("Backup " + current.file.getFileName() + " is "
                        + current.record.getType() + " but names no backup it builds on");
            }
            if (manifestsById == null) {
                manifestsById = manifestsIn(file.getParent());
            }
            Path baseManifest = manifestsById.get(baseId);
            if (baseManifest == null) {
                throw new BackupException("Backup " + current.file.getFileName() + " is "
                        + current.record.getType() + " and builds on backup " + baseId
                        + ", whose file and manifest are not in " + file.getParent()
                        + ". Put the whole chain, back to its full backup, in one folder.");
            }
            Path baseFile = Path.of(BackupManifest.artifactPathOf(baseManifest.toString()));
            if (!Files.isRegularFile(baseFile)) {
                throw new BackupException("The manifest " + baseManifest.getFileName()
                        + " is there but its backup file " + baseFile.getFileName() + " is not");
            }
            current = new Artifact(baseFile, BackupManifest.read(baseManifest), baseManifest);
            chain.addFirst(current);
            if (chain.size() > 1000) {
                throw new BackupException("The chain of " + file.getFileName() + " is longer than 1000 backups or loops");
            }
        }
        return new ArrayList<>(chain);
    }

    private static Map<String, Path> manifestsIn(Path folder) throws IOException {
        Map<String, Path> byId = new HashMap<>();
        try (Stream<Path> files = Files.list(folder)) {
            for (Path candidate : files.filter(p -> BackupManifest.isManifest(p.getFileName().toString())).toList()) {
                try {
                    byId.put(BackupManifest.read(candidate).getId(), candidate);
                } catch (IOException unreadable) {
                    // Not one of ours, or damaged: it cannot be a link of the chain either way.
                }
            }
        }
        return byId;
    }

    Path file() {
        return file;
    }

    BackupRecord record() {
        return record;
    }

    /** The manifest the record came from, or empty when it was worked out from the file. */
    Optional<Path> manifest() {
        return Optional.ofNullable(manifest);
    }
}
