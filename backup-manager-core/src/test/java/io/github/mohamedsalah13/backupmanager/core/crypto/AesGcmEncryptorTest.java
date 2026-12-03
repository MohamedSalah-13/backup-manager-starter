package io.github.mohamedsalah13.backupmanager.core.crypto;

import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AesGcmEncryptorTest {

    private static byte[] encrypt(AesGcmEncryptor encryptor, byte[] plaintext) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (OutputStream out = encryptor.encrypt(sink)) {
            out.write(plaintext);
        }
        return sink.toByteArray();
    }

    private static byte[] decrypt(AesGcmEncryptor encryptor, byte[] ciphertext) throws Exception {
        try (InputStream in = encryptor.decrypt(new ByteArrayInputStream(ciphertext))) {
            return in.readAllBytes();
        }
    }

    @Test
    void roundTripsShortPayload() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("correct horse battery staple");
        byte[] plaintext = "SELECT * FROM invoices;".getBytes(StandardCharsets.UTF_8);

        byte[] sealed = encrypt(encryptor, plaintext);

        assertThat(sealed).isNotEqualTo(plaintext);
        assertThat(decrypt(encryptor, sealed)).isEqualTo(plaintext);
    }

    @Test
    void roundTripsPayloadSpanningManyChunks() throws Exception {
        // 5 MiB against a 1 MiB chunk size exercises the chunk boundary logic.
        byte[] plaintext = new byte[5 * 1024 * 1024 + 12345];
        new Random(42).nextBytes(plaintext);
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("a-long-enough-password");

        byte[] sealed = encrypt(encryptor, plaintext);

        assertThat(decrypt(encryptor, sealed)).isEqualTo(plaintext);
    }

    @Test
    void roundTripsEmptyPayload() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] sealed = encrypt(encryptor, new byte[0]);

        assertThat(decrypt(encryptor, sealed)).isEmpty();
    }

    @Test
    void producesDifferentCiphertextForIdenticalInput() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] plaintext = "same input".getBytes(StandardCharsets.UTF_8);

        // A fresh salt and nonce prefix per artifact must make the outputs differ.
        assertThat(encrypt(encryptor, plaintext)).isNotEqualTo(encrypt(encryptor, plaintext));
    }

    @Test
    void rejectsWrongPassword() throws Exception {
        byte[] sealed = encrypt(AesGcmEncryptor.withPassword("right"), "secret".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("wrong"), sealed))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("password is wrong");
    }

    @Test
    void detectsTamperedCiphertext() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] sealed = encrypt(encryptor, "important data".getBytes(StandardCharsets.UTF_8));

        // Flip a bit well past the header, inside the sealed chunk.
        sealed[sealed.length - 5] ^= 0x01;

        assertThatThrownBy(() -> decrypt(encryptor, sealed))
                .isInstanceOf(BackupException.Crypto.class);
    }

    @Test
    void detectsTamperedHeader() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] sealed = encrypt(encryptor, "important data".getBytes(StandardCharsets.UTF_8));

        // The salt sits inside the header, which is bound in as additional authenticated data.
        sealed[15] ^= 0x01;

        assertThatThrownBy(() -> decrypt(encryptor, sealed))
                .isInstanceOf(BackupException.Crypto.class);
    }

    @Test
    void detectsTruncatedArtifact() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] plaintext = new byte[3 * 1024 * 1024];
        new Random(7).nextBytes(plaintext);
        byte[] sealed = encrypt(encryptor, plaintext);

        // Cut off the final chunk and the terminator, as a half-finished upload would.
        byte[] truncated = new byte[sealed.length - 1024];
        System.arraycopy(sealed, 0, truncated, 0, truncated.length);

        assertThatThrownBy(() -> decrypt(encryptor, truncated))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("truncated");
    }

    @Test
    void rejectsArtifactMissingOnlyItsTerminator() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] sealed = encrypt(encryptor, "data".getBytes(StandardCharsets.UTF_8));

        byte[] withoutTerminator = new byte[sealed.length - 4];
        System.arraycopy(sealed, 0, withoutTerminator, 0, withoutTerminator.length);

        assertThatThrownBy(() -> decrypt(encryptor, withoutTerminator))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("truncated");
    }

    @Test
    void roundTripsWithRawKey() throws Exception {
        byte[] key = AesGcmEncryptor.generateKey();
        AesGcmEncryptor encryptor = AesGcmEncryptor.withKey(key);
        byte[] plaintext = "raw key payload".getBytes(StandardCharsets.UTF_8);

        byte[] sealed = encrypt(encryptor, plaintext);

        assertThat(decrypt(AesGcmEncryptor.withKey(key), sealed)).isEqualTo(plaintext);
    }

    @Test
    void refusesPasswordWhenArtifactUsedRawKey() throws Exception {
        byte[] sealed = encrypt(AesGcmEncryptor.withKey(AesGcmEncryptor.generateKey()),
                "x".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("pw"), sealed))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("raw key");
    }

    @Test
    void rejectsPlaintextMasqueradingAsEncrypted() {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");

        assertThatThrownBy(() -> decrypt(encryptor, "not encrypted at all".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("magic header");
    }

    @Test
    void rejectsEmptyPassword() {
        assertThatThrownBy(() -> AesGcmEncryptor.withPassword(""))
                .isInstanceOf(BackupException.Configuration.class);
    }

    @Test
    void rejectsShortKey() {
        assertThatThrownBy(() -> AesGcmEncryptor.withKey(new byte[16]))
                .isInstanceOf(BackupException.Configuration.class)
                .hasMessageContaining("32 bytes");
    }

    // ------------------------------------------------ format 2 (issue #13)

    /** Header length of a password-based artifact: magic, version, kdf, iterations, salt, nonce prefix, chunk size. */
    private static final int PASSWORD_HEADER_BYTES = 5 + 1 + 1 + 4 + 1 + 16 + 8 + 4;
    private static final int SMALL_CHUNK = 4096;

    private static AesGcmEncryptor smallChunks(String password) {
        return AesGcmEncryptor.withPassword(password.toCharArray(), 10_000, SMALL_CHUNK);
    }

    private static int iterationsIn(byte[] sealed) {
        return ((sealed[7] & 0xFF) << 24) | ((sealed[8] & 0xFF) << 16) | ((sealed[9] & 0xFF) << 8) | (sealed[10] & 0xFF);
    }

    /** Where the first sealed chunk of a password-based artifact ends, in either format. */
    private static int endOfFirstChunk(byte[] sealed) {
        int frameStart = PASSWORD_HEADER_BYTES;
        int lengthAt = sealed[5] == 1 ? frameStart : frameStart + 1;
        int length = ((sealed[lengthAt] & 0xFF) << 24) | ((sealed[lengthAt + 1] & 0xFF) << 16)
                | ((sealed[lengthAt + 2] & 0xFF) << 8) | (sealed[lengthAt + 3] & 0xFF);
        return lengthAt + 4 + length;
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] joined = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, joined, first.length, second.length);
        return joined;
    }

    @Test
    void writesFormat2WithOwaspIterationsForSha256() throws Exception {
        byte[] sealed = encrypt(AesGcmEncryptor.withPassword("pw"), "x".getBytes(StandardCharsets.UTF_8));

        assertThat(sealed[5]).as("format version").isEqualTo((byte) 2);
        assertThat(iterationsIn(sealed)).isEqualTo(600_000);
    }

    @Test
    void aFileCutAtAChunkBoundaryIsRejectedWhateverEndIsPutBack() throws Exception {
        AesGcmEncryptor encryptor = smallChunks("pw");
        byte[] plaintext = new byte[3 * SMALL_CHUNK + 100];
        new Random(3).nextBytes(plaintext);
        byte[] sealed = encrypt(encryptor, plaintext);
        byte[] firstChunkOnly = Arrays.copyOf(sealed, endOfFirstChunk(sealed));

        // Format 1 accepted this: a zero-length frame was its end marker, and nothing authenticated it.
        assertThatThrownBy(() -> decrypt(encryptor, concat(firstChunkOnly, new byte[4])))
                .isInstanceOf(BackupException.Crypto.class);
        assertThatThrownBy(() -> decrypt(encryptor, firstChunkOnly))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("truncated");
    }

    @Test
    void aChunkRelabelledAsTheLastOneIsRejected() throws Exception {
        AesGcmEncryptor encryptor = smallChunks("pw");
        byte[] plaintext = new byte[2 * SMALL_CHUNK + 100];
        new Random(5).nextBytes(plaintext);
        byte[] sealed = encrypt(encryptor, plaintext);
        assertThat(sealed[5]).isEqualTo((byte) 2);

        // Keep the first chunk and mark it as the last: the mark is authenticated with the chunk.
        byte[] forged = Arrays.copyOf(sealed, endOfFirstChunk(sealed));
        forged[PASSWORD_HEADER_BYTES] = 1;

        assertThatThrownBy(() -> decrypt(encryptor, forged))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("altered");
    }

    @Test
    void anEmptyArtifactStillChecksThePassword() throws Exception {
        byte[] sealed = encrypt(AesGcmEncryptor.withPassword("right"), new byte[0]);

        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("wrong"), sealed))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("password is wrong");
    }

    @Test
    void rejectsBytesAfterTheLastChunk() throws Exception {
        AesGcmEncryptor encryptor = smallChunks("pw");
        byte[] sealed = encrypt(encryptor, "data".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> decrypt(encryptor, concat(sealed, new byte[]{1, 2, 3})))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("after the last chunk");
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void refusesAnImplausibleIterationCountBeforeDerivingAKey() throws Exception {
        byte[] sealed = encrypt(smallChunks("pw"), "data".getBytes(StandardCharsets.UTF_8));
        // The header is only authenticated once a key exists, so a corrupt count must be caught
        // first: deriving with two billion iterations would hold the restore for hours.
        sealed[7] = 0x7F;
        sealed[8] = (byte) 0xFF;
        sealed[9] = (byte) 0xFF;
        sealed[10] = (byte) 0xFF;

        assertThatThrownBy(() -> decrypt(smallChunks("pw"), sealed))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("iteration count");
    }

    // ------------------------------------ artifacts written in format 1

    /** The plaintext of the format 1 fixtures, as they were written before format 2 existed. */
    private static byte[] format1Plaintext() {
        StringBuilder text = new StringBuilder();
        for (int i = 1; i <= 400; i++) {
            text.append("line ").append(i).append(" of a backup written in format 1\n");
        }
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void theHeaderSaysHowAnArtifactWasEncryptedWithoutAKey() throws Exception {
        byte[] sealedWithPassword = encrypt(AesGcmEncryptor.withPassword("pw"), new byte[10]);
        assertThat(AesGcmEncryptor.readHeader(new ByteArrayInputStream(sealedWithPassword))).hasValue(
                new AesGcmEncryptor.Header(2, true, AesGcmEncryptor.DEFAULT_ITERATIONS, 1024 * 1024));

        byte[] sealedWithKey = encrypt(AesGcmEncryptor.withKey(AesGcmEncryptor.generateKey()), new byte[10]);
        assertThat(AesGcmEncryptor.readHeader(new ByteArrayInputStream(sealedWithKey))).hasValue(
                new AesGcmEncryptor.Header(2, false, 0, 1024 * 1024));

        // Written by 0.1.0.
        assertThat(AesGcmEncryptor.readHeader(new ByteArrayInputStream(fixture("v1-password.b64"))))
                .get().extracting(AesGcmEncryptor.Header::formatVersion, AesGcmEncryptor.Header::passwordBased)
                .containsExactly(1, true);

        assertThat(AesGcmEncryptor.readHeader(new ByteArrayInputStream("plain text".getBytes(StandardCharsets.UTF_8))))
                .isEmpty();
        assertThat(AesGcmEncryptor.readHeader(new ByteArrayInputStream(new byte[0]))).isEmpty();

        byte[] newerFormat = sealedWithPassword.clone();
        newerFormat[5] = 9;
        assertThatThrownBy(() -> AesGcmEncryptor.readHeader(new ByteArrayInputStream(newerFormat)))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("version 9");
    }

    private static byte[] fixture(String name) throws IOException {
        try (InputStream in = AesGcmEncryptorTest.class.getResourceAsStream("/crypto/" + name)) {
            assertThat(in).as(name).isNotNull();
            return Base64.getMimeDecoder().decode(in.readAllBytes());
        }
    }

    @Test
    void stillReadsArtifactsWrittenInFormat1() throws Exception {
        byte[] withPassword = fixture("v1-password.b64");
        byte[] withKey = fixture("v1-raw-key.b64");
        byte[] empty = fixture("v1-password-empty.b64");
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) i;
        }

        assertThat(withPassword[5]).isEqualTo((byte) 1);
        assertThat(decrypt(AesGcmEncryptor.withPassword("v1-fixture-password"), withPassword))
                .isEqualTo(format1Plaintext());
        assertThat(decrypt(AesGcmEncryptor.withKey(key), withKey)).isEqualTo(format1Plaintext());
        assertThat(decrypt(AesGcmEncryptor.withPassword("v1-fixture-password"), empty)).isEmpty();
    }

    @Test
    void aFormat1ArtifactStillDetectsAWrongPasswordAndTampering() throws Exception {
        byte[] withPassword = fixture("v1-password.b64");

        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("not the password"), withPassword))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("password is wrong");

        byte[] flipped = withPassword.clone();
        flipped[flipped.length - 10] ^= 0x01;
        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("v1-fixture-password"), flipped))
                .isInstanceOf(BackupException.Crypto.class);
    }

    @Test
    void readsSingleBytesAndBulkIdentically() throws Exception {
        AesGcmEncryptor encryptor = AesGcmEncryptor.withPassword("pw");
        byte[] plaintext = new byte[100_000];
        new Random(11).nextBytes(plaintext);
        byte[] sealed = encrypt(encryptor, plaintext);

        ByteArrayOutputStream oneByteAtATime = new ByteArrayOutputStream();
        try (InputStream in = encryptor.decrypt(new ByteArrayInputStream(sealed))) {
            int b;
            while ((b = in.read()) != -1) {
                oneByteAtATime.write(b);
            }
        }

        assertThat(oneByteAtATime.toByteArray()).isEqualTo(plaintext);
    }
}
