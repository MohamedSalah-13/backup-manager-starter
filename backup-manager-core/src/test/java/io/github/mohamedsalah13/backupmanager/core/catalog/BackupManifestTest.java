package io.github.mohamedsalah13.backupmanager.core.catalog;

import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.model.StoredLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BackupManifestTest {

    @TempDir
    Path temp;

    @Test
    void roundTripsEverythingARestoreNeeds() throws IOException {
        BackupRecord record = new BackupRecord();
        record.setJobName("sales");
        record.setSourceType("mysql");
        record.setType(BackupType.INCREMENTAL);
        record.setStatus(BackupStatus.PARTIAL);
        record.setStartedAt(Instant.parse("2026-08-02T14:30:12Z"));
        record.setFinishedAt(Instant.parse("2026-08-02T14:31:00Z"));
        record.setFileName("sales-20260802-143012.sql.gz.enc");
        record.setStoredSize(4096);
        record.setRawSize(65536);
        record.setCompressorId("gzip");
        record.setEncrypted(true);
        record.setChecksum("abc123");
        record.setBaseRecordId("the-full-backup");
        record.addLocation(StoredLocation.success("disk", "sales/sales-20260802-143012.sql.gz.enc", 4096));
        record.addLocation(StoredLocation.failure("nas", "sales/sales-20260802-143012.sql.gz.enc", "offline"));
        record.putAttribute("dumpStrategy", "jdbc");

        Path file = temp.resolve("record" + BackupManifest.SUFFIX);
        BackupManifest.write(record, file);
        BackupRecord read = BackupManifest.read(file);

        assertThat(read.getId()).isEqualTo(record.getId());
        assertThat(read.getJobName()).isEqualTo("sales");
        assertThat(read.getType()).isEqualTo(BackupType.INCREMENTAL);
        assertThat(read.getStatus()).isEqualTo(BackupStatus.PARTIAL);
        assertThat(read.getStartedAt()).isEqualTo(record.getStartedAt());
        assertThat(read.getFileName()).isEqualTo(record.getFileName());
        assertThat(read.getStoredSize()).isEqualTo(4096);
        assertThat(read.getCompressorId()).isEqualTo("gzip");
        assertThat(read.isEncrypted()).isTrue();
        assertThat(read.getChecksum()).isEqualTo("abc123");
        assertThat(read.getBaseRecordId()).isEqualTo("the-full-backup");
        assertThat(read.getLocations()).hasSize(2);
        assertThat(read.availableLocations()).hasSize(1);
        assertThat(read.getAttributes()).containsEntry("dumpStrategy", "jdbc");
    }

    @Test
    void refusesAManifestFromANewerFormat() throws IOException {
        Path file = temp.resolve("future" + BackupManifest.SUFFIX);
        Files.writeString(file, "{\"formatVersion\": 99, \"record\": {\"id\": \"x\"}}");

        assertThatThrownBy(() -> BackupManifest.read(file))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("newer than this build");
    }

    @Test
    void refusesAFileThatHoldsNoRecord() throws IOException {
        Path file = temp.resolve("empty" + BackupManifest.SUFFIX);
        Files.writeString(file, "{}");

        assertThatThrownBy(() -> BackupManifest.read(file))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("no backup record");
    }

    @Test
    void toleratesFieldsAddedByALaterBuild() throws IOException {
        Path file = temp.resolve("extra" + BackupManifest.SUFFIX);
        Files.writeString(file, "{\"formatVersion\": 1, \"addedLater\": true,"
                + " \"record\": {\"id\": \"x\", \"jobName\": \"sales\", \"alsoAddedLater\": 1}}");

        assertThat(BackupManifest.read(file).getJobName()).isEqualTo("sales");
    }

    @Test
    void mapsBetweenAnArtifactAndItsManifest() {
        String artifact = "sales/sales-20260802-143012.sql.gz";
        String manifest = BackupManifest.pathFor(artifact);

        assertThat(manifest).isEqualTo("sales/sales-20260802-143012.sql.gz.manifest.json");
        assertThat(BackupManifest.isManifest(manifest)).isTrue();
        assertThat(BackupManifest.isManifest(artifact)).isFalse();
        assertThat(BackupManifest.isManifest(BackupManifest.SUFFIX)).isFalse();
        assertThat(BackupManifest.artifactPathOf(manifest)).isEqualTo(artifact);
    }
}
