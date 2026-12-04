package io.github.mohamedsalah13.backupmanager.storage.s3;

import io.github.mohamedsalah13.backupmanager.core.BackupManager;
import io.github.mohamedsalah13.backupmanager.core.api.ProgressCallback;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider;
import io.github.mohamedsalah13.backupmanager.core.api.StorageProvider.RemoteEntry;
import io.github.mohamedsalah13.backupmanager.core.catalog.CatalogRebuilder;
import io.github.mohamedsalah13.backupmanager.core.engine.RestoreEngine;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import io.github.mohamedsalah13.backupmanager.core.model.BackupJob;
import io.github.mohamedsalah13.backupmanager.core.model.BackupRecord;
import io.github.mohamedsalah13.backupmanager.core.model.BackupStatus;
import io.github.mohamedsalah13.backupmanager.core.model.BackupType;
import io.github.mohamedsalah13.backupmanager.core.settings.BackupSettings;
import io.github.mohamedsalah13.backupmanager.core.settings.InMemorySecretStore;
import io.github.mohamedsalah13.backupmanager.core.source.FileSystemBackupSource;
import io.github.mohamedsalah13.backupmanager.core.storage.StorageCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListMultipartUploadsRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The S3 provider against an S3 server over HTTP, configured the way the README tells people to
 * point it at an S3-compatible service.
 *
 * <p>The server is Adobe's S3Mock in a container; MinIO no longer publishes images that can be
 * pulled without an account. {@code -Dbackup.test.s3=http://host:port}, with
 * {@code backup.test.s3.user} and {@code backup.test.s3.password}, runs the same tests against
 * a service you already run instead, a MinIO for one. Without either the tests are skipped.
 */
class S3StorageProviderTest {

    private static final String IMAGE = "adobe/s3mock:5.2.3";
    private static final int PORT = 9090;

    private static String endpoint;
    private static String user;
    private static String password;

    @TempDir
    Path temp;

    private S3Client admin;
    private String bucket;
    private final List<AutoCloseable> closeLater = new ArrayList<>();

    @BeforeAll
    static void findS3() {
        endpoint = System.getProperty("backup.test.s3");
        if (endpoint != null) {
            user = System.getProperty("backup.test.s3.user", "minioadmin");
            password = System.getProperty("backup.test.s3.password", "minioadmin");
            return;
        }
        Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(),
                "No S3 service to test against: start Docker, or pass -Dbackup.test.s3=http://host:port");
        String osType = DockerClientFactory.instance().getInfo().getOsType();
        Assumptions.assumeTrue(osType == null || "linux".equalsIgnoreCase(osType),
                "The S3Mock image is a Linux image");
        // Never stopped by hand: Testcontainers removes it when the JVM exits.
        GenericContainer<?> s3 = new GenericContainer<>(IMAGE).withExposedPorts(PORT);
        s3.start();
        endpoint = "http://" + s3.getHost() + ":" + s3.getMappedPort(PORT);
        // S3Mock checks no signatures; any keys do.
        user = "test-access-key";
        password = "test-secret-key";
    }

    @BeforeEach
    void createBucket() {
        admin = S3Client.builder()
                .endpointOverride(URI.create(endpoint))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(user, password)))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
        bucket = "bm-" + UUID.randomUUID().toString().substring(0, 13);
        admin.createBucket(b -> b.bucket(bucket));
    }

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable closeable : closeLater) {
            closeable.close();
        }
        if (admin != null) {
            admin.close();
        }
    }

    @Test
    void storesFetchesListsAndDeletesAnArtifact() throws Exception {
        S3StorageProvider s3 = provider(b -> b.keyPrefix("nightly"));
        s3.init();
        Path artifact = randomFile("shop.sql.gz", 300 * 1024);

        String stored = s3.store(artifact, "shop/shop-1.sql.gz", ProgressCallback.NOOP);

        assertThat(stored).isEqualTo("nightly/shop/shop-1.sql.gz");
        assertThat(s3.exists(stored)).isTrue();
        Path fetched = temp.resolve("fetched/shop.sql.gz");
        s3.fetch(stored, fetched, ProgressCallback.NOOP);
        assertThat(fetched).hasSameBinaryContentAs(artifact);

        List<RemoteEntry> listed = s3.list("shop");
        assertThat(listed).singleElement().satisfies(entry -> {
            assertThat(entry.fileName()).isEqualTo("shop-1.sql.gz");
            assertThat(entry.size()).isEqualTo(Files.size(artifact));
            assertThat(entry.lastModified()).isNotNull();
        });
        // What a listing returns is what the catalog rebuild hands back to the provider.
        assertThat(s3.exists(listed.get(0).path())).isTrue();

        s3.delete(stored);
        assertThat(s3.exists(stored)).isFalse();
        // Retention may delete a copy someone already removed by hand.
        s3.delete(stored);
    }

    @Test
    void aLargeArtifactGoesUpInPartsAndComesBackWhole() throws Exception {
        S3StorageProvider s3 = provider(b -> b.multipartThreshold(1024 * 1024).partSize(1));
        Path artifact = randomFile("big.sql.gz", 11 * 1024 * 1024 + 3);
        List<String> steps = new ArrayList<>();

        String stored = s3.store(artifact, "big.sql.gz",
                p -> steps.add(p.detail()));

        // The part size was clamped up to the 5 MB that S3 requires, so 11 MB is three parts.
        assertThat(steps).containsExactly(
                "Uploading part 1 to S3", "Uploading part 2 to S3", "Uploading part 3 to S3");
        String eTag = admin.headObject(HeadObjectRequest.builder().bucket(bucket).key(stored).build()).eTag();
        assertThat(eTag).as("a multipart object's ETag ends in its part count").endsWith("-3\"");
        Path fetched = temp.resolve("big-fetched");
        s3.fetch(stored, fetched, ProgressCallback.NOOP);
        assertThat(fetched).hasSameBinaryContentAs(artifact);
    }

    @Test
    void aMultipartUploadThatFailsLeavesNoPartsBehind() throws Exception {
        S3StorageProvider s3 = provider(b -> b.multipartThreshold(1024 * 1024).partSize(1));
        Path artifact = randomFile("big.sql.gz", 11 * 1024 * 1024);

        assertThatThrownBy(() -> s3.store(artifact, "big.sql.gz", p -> {
            if (String.valueOf(p.detail()).contains("part 2")) {
                throw new IllegalStateException("connection dropped");
            }
        })).isInstanceOf(IOException.class).hasMessageContaining("connection dropped");

        // Parts of an upload never completed or aborted are billed until a lifecycle rule clears them.
        assertThat(admin.listMultipartUploads(ListMultipartUploadsRequest.builder().bucket(bucket).build())
                .uploads()).isEmpty();
        assertThat(s3.exists("big.sql.gz")).isFalse();
    }

    @Test
    void aListingReadsPastTheFirstThousandObjects() throws Exception {
        S3StorageProvider s3 = provider(b -> b.keyPrefix("nightly"));
        for (int i = 0; i < 1003; i++) {
            admin.putObject(PutObjectRequest.builder().bucket(bucket).key("nightly/many/" + i + ".gz").build(),
                    RequestBody.fromString("x"));
        }

        assertThat(s3.list("many")).hasSize(1003);
    }

    @Test
    void aMissingArtifactIsReportedAsMissing() throws Exception {
        S3StorageProvider s3 = provider(UnaryOperator.identity());

        assertThat(s3.exists("nowhere.sql.gz")).isFalse();
        assertThatThrownBy(() -> s3.fetch("nowhere.sql.gz", temp.resolve("x"), ProgressCallback.NOOP))
                .isInstanceOf(FileNotFoundException.class);
    }

    @Test
    void aMissingBucketIsCreatedOnlyWhenThatWasAskedFor() throws Exception {
        String missing = bucket + "-new";

        assertThatThrownBy(() -> provider(missing, UnaryOperator.identity()).init())
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining(missing);

        provider(missing, b -> b.createBucketIfMissing(true)).init();
        admin.headBucket(HeadBucketRequest.builder().bucket(missing).build());
    }

    @Test
    void aCatalogLostWithTheMachineIsRebuiltFromTheBucketAndRestores() throws Exception {
        // The job's folder has the same name as the provider's key prefix: "erp/erp/...".
        Path data = Files.createDirectories(temp.resolve("data"));
        Files.writeString(data.resolve("invoices.csv"), "1,شركة النور,100.00\n", StandardCharsets.UTF_8);
        BackupRecord original;
        try (BackupManager first = manager(temp.resolve("machine-1"), data)) {
            original = first.backupNow("erp", BackupType.FULL, ProgressCallback.NOOP);
            assertThat(original.getStatus()).isEqualTo(BackupStatus.SUCCESS);
        }

        Path restored = temp.resolve("restored");
        try (BackupManager second = manager(temp.resolve("machine-2"), data, restored)) {
            CatalogRebuilder.Result result = second.importFromDestinations("erp");

            assertThat(result.problems()).isEmpty();
            assertThat(result.imported()).isEqualTo(1);
            BackupRecord found = second.history("erp").get(0);
            assertThat(found.getId()).isEqualTo(original.getId());
            second.restore(found.getId(), new RestoreEngine.RestoreOptions(), ProgressCallback.NOOP);
        }
        // Each root is archived under its own folder name.
        assertThat(restored.resolve("data/invoices.csv")).hasContent("1,شركة النور,100.00\n");
    }

    private BackupManager manager(Path machine, Path data) {
        return manager(machine, data, data);
    }

    private BackupManager manager(Path machine, Path data, Path restoreTo) {
        return BackupManager.builder()
                .storageRoot(machine)
                .job(BackupJob.builder("erp")
                        .source(new FileSystemBackupSource(data).restoreTo(restoreTo))
                        .destination(provider(b -> b.keyPrefix("erp")))
                        .maxRetries(0)
                        .build())
                .build();
    }

    private S3StorageProvider provider(UnaryOperator<S3StorageProvider.Builder> settings) {
        return provider(bucket, settings);
    }

    /** Configured as the README shows for an S3-compatible service: an endpoint and keys. */
    private S3StorageProvider provider(String bucketName, UnaryOperator<S3StorageProvider.Builder> settings) {
        S3StorageProvider provider = settings.apply(S3StorageProvider.builder(bucketName)
                        .endpoint(endpoint)
                        .region("us-east-1")
                        .credentials(user, password))
                .build();
        closeLater.add(provider);
        return provider;
    }

    private Path randomFile(String name, int size) throws IOException {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return Files.write(temp.resolve(name), bytes);
    }

    @Test
    void settingsMakeADestinationThatPassesTheConnectionTestAndLeavesNothing() throws Exception {
        BackupSettings settings = BackupSettings.create().withDestinations(List.of(
                BackupSettings.Destination.create(S3DestinationType.ID, "offsite", Map.of(
                        "bucket", bucket, "region", "us-east-1", "endpoint", endpoint,
                        "keyPrefix", "nightly", "accessKey", user))));
        InMemorySecretStore secrets = new InMemorySecretStore();
        secrets.put(settings.secretKey(settings.getDestinations().get(0), "secretKey"), password.toCharArray());

        StorageProvider offsite = settings.createDestinations(secrets).get(0);
        closeLater.add(offsite);
        StorageCheck.Result result = StorageCheck.run(offsite);

        assertThat(result.ok()).as("%s", result).isTrue();
        assertThat(keys()).isEmpty();
        assertThat(settings.toJson()).doesNotContain(password);
    }

    private List<String> keys() {
        return admin.listObjectsV2(ListObjectsV2Request.builder().bucket(bucket).build())
                .contents().stream().map(S3Object::key).toList();
    }
}
