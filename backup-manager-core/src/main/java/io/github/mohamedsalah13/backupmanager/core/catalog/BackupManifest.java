package io.github.mohamedsalah13.backupmanager.core.catalog;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The small JSON file stored beside every artifact, holding the catalog entry that
 * describes it.
 *
 * <p>The catalog lives on the machine being backed up, which is exactly the machine a
 * restore has to work without. A manifest travels with each artifact, so the catalog can be
 * rebuilt from a destination alone: see {@link CatalogRebuilder}.
 *
 * <p>A manifest is written in the clear even when the artifact is encrypted. It carries
 * what a restore needs to reverse the pipeline — codec, checksum, chain link — and never a
 * password or a key, because {@link BackupRecord} holds neither.
 */
public final class BackupManifest {

    /** Appended to the artifact's name: {@code sales-20260802-143012.sql.gz.manifest.json}. */
    public static final String SUFFIX = ".manifest.json";

    /** Bumped only when a reader of the previous version could misread the file. */
    public static final int FORMAT_VERSION = 1;

    private static final ObjectMapper MAPPER = newMapper();

    private BackupManifest() {
    }

    /** One mapper configuration for every place a record is written, so they stay readable by each other. */
    static ObjectMapper newMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .enable(SerializationFeature.INDENT_OUTPUT)
                // Tolerate records written by a newer build that added fields.
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);
    }

    public static boolean isManifest(String fileName) {
        return fileName != null && fileName.endsWith(SUFFIX) && fileName.length() > SUFFIX.length();
    }

    public static String pathFor(String artifactPath) {
        return artifactPath + SUFFIX;
    }

    /** Inverse of {@link #pathFor}. */
    public static String artifactPathOf(String manifestPath) {
        if (!isManifest(manifestPath)) {
            throw new IllegalArgumentException("Not a manifest path: " + manifestPath);
        }
        return manifestPath.substring(0, manifestPath.length() - SUFFIX.length());
    }

    public static void write(BackupRecord record, Path file) throws IOException {
        MAPPER.writeValue(file.toFile(), new Envelope(FORMAT_VERSION, record));
    }

    /**
     * @throws IOException when the file is not a manifest this build can read
     */
    public static BackupRecord read(Path file) throws IOException {
        Envelope envelope = MAPPER.readValue(Files.readAllBytes(file), Envelope.class);
        if (envelope == null || envelope.record() == null || envelope.record().getId() == null) {
            throw new IOException("Manifest holds no backup record");
        }
        if (envelope.formatVersion() > FORMAT_VERSION) {
            throw new IOException("Manifest format version " + envelope.formatVersion()
                    + " is newer than this build understands (" + FORMAT_VERSION + ")");
        }
        return envelope.record();
    }

    private record Envelope(int formatVersion, BackupRecord record) {
    }
}
