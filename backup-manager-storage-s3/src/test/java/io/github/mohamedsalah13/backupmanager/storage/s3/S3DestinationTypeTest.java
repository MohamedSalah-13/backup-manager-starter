package io.github.mohamedsalah13.backupmanager.storage.s3;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationTypes;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S3 as settings name it (#19): offered with this module, its secret key kept out of the settings. */
class S3DestinationTypeTest {

    private final DestinationType s3 = DestinationTypes.require(S3DestinationType.ID);

    @Test
    void isOfferedWhenThisModuleIsOnTheClasspathAndOnlyTheSecretKeyIsSecret() {
        assertThat(s3).isInstanceOf(S3DestinationType.class);
        assertThat(s3.fields()).filteredOn(DestinationType.Field::isSecret)
                .extracting(DestinationType.Field::key).containsExactly("secretKey");
    }

    @Test
    void makesANamedBucketDestinationWithoutConnecting() throws Exception {
        try (StorageProvider provider = s3.create("offsite", Map.of(
                "bucket", "backups", "region", "us-east-1", "endpoint", "http://localhost:1",
                "accessKey", "key", "secretKey", "secret", "createBucketIfMissing", "true"))) {
            assertThat(provider).isInstanceOf(S3StorageProvider.class);
            assertThat(provider.name()).isEqualTo("offsite");
        }
        assertThat(s3.summary(Map.of("bucket", "backups", "keyPrefix", "nightly"))).isEqualTo("backups/nightly");
    }

    @Test
    void refusesAnAccessKeyWithoutItsSecretAndABadEndpoint() {
        assertThatThrownBy(() -> s3.create("offsite", Map.of("bucket", "b", "region", "us-east-1", "accessKey", "key")))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("an access key ID but no secret key");
        assertThatThrownBy(() -> s3.create("offsite", Map.of("region", "us-east-1")))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("has no bucket");
        assertThatThrownBy(() -> s3.create("offsite", Map.of("bucket", "b", "region", "us-east-1",
                "endpoint", "not a valid uri")))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("could not be set up");
    }
}
