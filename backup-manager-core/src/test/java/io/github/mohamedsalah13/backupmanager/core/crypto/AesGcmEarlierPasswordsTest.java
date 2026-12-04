package io.github.mohamedsalah13.backupmanager.core.crypto;

import io.github.mohamedsalah13.backupmanager.core.model.BackupException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A job whose password changed, or whose encryption was turned off, still opens what it wrote before (#19). */
class AesGcmEarlierPasswordsTest {

    private static final byte[] PAYLOAD = "INSERT INTO invoices VALUES (1);".getBytes(StandardCharsets.UTF_8);

    @Test
    void aChangedPasswordEncryptsWithTheNewOneAndStillOpensWhatTheOldOneEncrypted() throws Exception {
        byte[] madeBefore = encrypt(AesGcmEncryptor.withPassword("old password"), PAYLOAD);
        AesGcmEncryptor changed = AesGcmEncryptor.withPasswords("new password".toCharArray(),
                List.of("old password".toCharArray()));

        assertThat(decrypt(changed, madeBefore)).isEqualTo(PAYLOAD);

        byte[] madeAfter = encrypt(changed, PAYLOAD);
        assertThat(decrypt(AesGcmEncryptor.withPassword("new password"), madeAfter)).isEqualTo(PAYLOAD);
        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("old password"), madeAfter))
                .isInstanceOf(BackupException.Crypto.class);
    }

    @Test
    void theOneThatOpensTheFirstChunkOpensEveryChunkAfterIt() throws Exception {
        byte[] large = new byte[3 * 4096 + 100];
        new Random(19).nextBytes(large);
        byte[] madeBefore = encrypt(AesGcmEncryptor.withPassword("first".toCharArray(), 10_000, 4096), large);

        AesGcmEncryptor changed = AesGcmEncryptor.withPasswords("third".toCharArray(),
                List.of("second".toCharArray(), "first".toCharArray()));

        assertThat(decrypt(changed, madeBefore)).isEqualTo(large);
    }

    @Test
    void whenNoneOpensItTheErrorSaysHowManyWereTried() throws Exception {
        byte[] sealed = encrypt(AesGcmEncryptor.withPassword("the real one"), new byte[0]);
        AesGcmEncryptor wrong = AesGcmEncryptor.withPasswords("guess".toCharArray(),
                List.of("another guess".toCharArray()));

        assertThatThrownBy(() -> decrypt(wrong, sealed))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("None of the 2 passwords opens it");
    }

    @Test
    void decryptOnlyWritesInTheClearAndStillOpensWhatWasEncrypted() throws Exception {
        byte[] madeBefore = encrypt(AesGcmEncryptor.withPassword("kept"), PAYLOAD);
        AesGcmEncryptor off = AesGcmEncryptor.decryptOnly(List.of("kept".toCharArray()));

        assertThat(off.isEnabled()).isFalse();
        assertThat(off.canDecrypt()).isTrue();
        assertThat(off.extension()).isEmpty();
        assertThat(encrypt(off, PAYLOAD)).isEqualTo(PAYLOAD);
        assertThat(decrypt(off, madeBefore)).isEqualTo(PAYLOAD);
    }

    @Test
    void decryptOnlyNeedsAPasswordAndNoneMayBeEmpty() {
        assertThatThrownBy(() -> AesGcmEncryptor.decryptOnly(List.of()))
                .isInstanceOf(BackupException.Configuration.class);
        assertThatThrownBy(() -> AesGcmEncryptor.withPasswords("ok".toCharArray(), List.of(new char[0])))
                .isInstanceOf(BackupException.Configuration.class);
    }

    @Test
    void anEncryptorWithOnePasswordReportsTheWrongPasswordAsBefore() throws Exception {
        byte[] sealed = encrypt(AesGcmEncryptor.withPassword("right"), PAYLOAD);

        assertThat(AesGcmEncryptor.withPassword("right").canDecrypt()).isTrue();
        assertThatThrownBy(() -> decrypt(AesGcmEncryptor.withPassword("wrong"), sealed))
                .isInstanceOf(BackupException.Crypto.class)
                .hasMessageContaining("The password is wrong or the artifact has been altered");
    }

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
}
