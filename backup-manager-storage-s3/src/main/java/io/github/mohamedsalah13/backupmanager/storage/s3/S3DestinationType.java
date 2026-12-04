package io.github.mohamedsalah13.backupmanager.storage.s3;

import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.settings.DestinationType;

import java.util.List;
import java.util.Map;

/**
 * An S3 bucket, on Amazon or on an S3-compatible service, for
 * {@link io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings}. Registered with
 * {@link java.util.ServiceLoader}, so settings offer it whenever this module is on the classpath.
 * The secret access key is kept in the settings' secret store.
 */
public final class S3DestinationType implements DestinationType {

    public static final String ID = "s3";

    static final String BUCKET = "bucket";
    static final String REGION = "region";
    static final String ENDPOINT = "endpoint";
    static final String KEY_PREFIX = "keyPrefix";
    static final String ACCESS_KEY = "accessKey";
    static final String SECRET_KEY = "secretKey";
    static final String CREATE_BUCKET = "createBucketIfMissing";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "Amazon S3 or an S3-compatible service";
    }

    @Override
    public List<Field> fields() {
        return List.of(
                new Field(BUCKET, Kind.TEXT, true, "Bucket", null),
                new Field(REGION, Kind.TEXT, true, "Region",
                        "Such as eu-central-1. An S3-compatible service takes any, such as us-east-1"),
                new Field(ENDPOINT, Kind.TEXT, false, "Endpoint",
                        "Only for an S3-compatible service, such as https://s3.example.com"),
                new Field(KEY_PREFIX, Kind.TEXT, false, "Folder in the bucket", null),
                new Field(ACCESS_KEY, Kind.TEXT, false, "Access key ID",
                        "Leave both keys empty to use this machine's AWS credentials"),
                new Field(SECRET_KEY, Kind.SECRET, false, "Secret access key", null),
                new Field(CREATE_BUCKET, Kind.FLAG, false, "Create the bucket if it is missing", null));
    }

    @Override
    public StorageProvider create(String name, Map<String, String> values) {
        String bucket = value(values, BUCKET);
        if (bucket == null) {
            throw new BackupException.Configuration("Destination '" + name + "' has no bucket");
        }
        String accessKey = value(values, ACCESS_KEY);
        String secretKey = value(values, SECRET_KEY);
        if ((accessKey == null) != (secretKey == null)) {
            throw new BackupException.Configuration("Destination '" + name + "' has "
                    + (accessKey == null ? "a secret key but no access key ID" : "an access key ID but no secret key"));
        }
        try {
            S3StorageProvider.Builder builder = S3StorageProvider.builder(bucket)
                    .name(name)
                    .region(value(values, REGION))
                    .endpoint(value(values, ENDPOINT))
                    .keyPrefix(value(values, KEY_PREFIX))
                    .createBucketIfMissing(Boolean.parseBoolean(values.get(CREATE_BUCKET)));
            if (accessKey != null) {
                builder.credentials(accessKey, secretKey);
            }
            return builder.build();
        } catch (BackupException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BackupException.Configuration(
                    "Destination '" + name + "' could not be set up: " + e.getMessage(), e);
        }
    }

    @Override
    public String summary(Map<String, String> values) {
        String bucket = values.getOrDefault(BUCKET, "");
        String prefix = value(values, KEY_PREFIX);
        return prefix == null ? bucket : bucket + "/" + prefix;
    }

    private static String value(Map<String, String> values, String key) {
        String value = values.get(key);
        return value == null || value.isBlank() ? null : value.trim();
    }
}
