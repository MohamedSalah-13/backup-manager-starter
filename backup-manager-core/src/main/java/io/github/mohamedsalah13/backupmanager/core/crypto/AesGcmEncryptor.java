package io.github.mohamedsalah13.backupmanager.core.crypto;

import io.github.mohamedsalah13.backupmanager.core.api.Encryptor;
import io.github.mohamedsalah13.backupmanager.core.model.BackupException;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/**
 * Authenticated encryption with AES-256-GCM over independently sealed chunks.
 *
 * <p>Plain {@code CipherOutputStream} is a poor fit for backups: GCM only verifies its tag
 * at the very end, so a multi-gigabyte artifact has to be fully buffered or fully trusted
 * before anything can be used, and some JDK versions swallow the tag failure entirely.
 * Sealing fixed-size chunks instead means corruption is caught within one chunk and memory
 * stays flat.
 *
 * <p>Wire format 2, written since 0.2.0, all integers big-endian:
 * <pre>
 *   "BMENC" | version(1)=2 | kdfId(1) | iterations(4) | saltLen(1) | salt | noncePrefix(8) | chunkSize(4)
 *   repeated: last(1) | cipherLen(4) | ciphertext+tag
 * </pre>
 *
 * <p>The nonce for chunk <i>i</i> is the 8-byte per-file random prefix followed by <i>i</i>
 * as a 4-byte counter, so no nonce is ever reused under one key. Each chunk is sealed with the
 * header, its index and its {@code last} flag as additional authenticated data, the way the
 * STREAM construction does it. That makes header tampering, reordering and truncation all
 * detectable: every chunk but the last is exactly {@code chunkSize} long and flagged 0, the last
 * one is flagged 1, and it is always written, empty if need be. A file cut at a chunk boundary
 * has no flagged chunk, a chunk relabelled as the last fails its tag, and nothing may follow
 * the last chunk. An empty payload still carries one sealed chunk, so a wrong password is caught
 * even then.
 *
 * <p>Format 1, written up to 0.1.0, is still read. It ended with a zero-length frame that no tag
 * covered, so a file cut at a chunk boundary with four zero bytes appended decrypted cleanly
 * with part of its content, and an empty file decrypted under any password. The checksum the
 * catalog keeps for every backup still catches both on a normal restore.
 *
 * <p>A job whose password changed still restores what it wrote before:
 * {@link #withPasswords(char[], List)} encrypts with the new password and decrypts with whichever
 * of the passwords opens the first chunk. {@link #decryptOnly(List)} does the same for a job whose
 * encryption was turned off.
 */
public final class AesGcmEncryptor implements Encryptor {

    public static final String ID = "aes-gcm";

    private static final byte[] MAGIC = {'B', 'M', 'E', 'N', 'C'};
    /** Ends with an unauthenticated zero-length frame. Read, never written. */
    static final byte FORMAT_1 = 1;
    /** Every chunk carries an authenticated {@code last} flag. */
    static final byte FORMAT_2 = 2;
    private static final byte WRITTEN_FORMAT = FORMAT_2;
    private static final byte KDF_PBKDF2_SHA256 = 1;
    /** Key supplied directly by the caller; no salt or iteration count applies. */
    private static final byte KDF_RAW = 2;

    private static final int KEY_BITS = 256;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;
    private static final int SALT_BYTES = 16;
    private static final int NONCE_PREFIX_BYTES = 8;
    private static final int NONCE_BYTES = 12;
    /** 1 MiB keeps per-chunk tag overhead negligible while bounding memory. */
    private static final int DEFAULT_CHUNK_SIZE = 1024 * 1024;
    /** Refuse absurd headers rather than allocating whatever a corrupt file asks for. */
    private static final int MAX_CHUNK_SIZE = 64 * 1024 * 1024;
    /**
     * OWASP's recommendation for PBKDF2-HMAC-SHA256. (210,000 is its figure for HMAC-SHA512, and
     * was this library's default up to 0.1.0.) The count is stored in every artifact, so raising
     * it never affects reading older ones.
     */
    static final int DEFAULT_ITERATIONS = 600_000;
    /**
     * Refuse more than this. The header is only authenticated once a key has been derived, so a
     * corrupt count would otherwise hold a restore for hours before failing.
     */
    private static final int MAX_ITERATIONS = 10_000_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** Encrypts, and is tried first when decrypting. Null for a raw key and for {@link #decryptOnly}. */
    private final char[] password;
    /** Tried in this order when {@link #password} does not open an artifact. */
    private final List<char[]> earlier;
    private final byte[] rawKey;
    private final int iterations;
    private final int chunkSize;

    /** Derivation is slow by design, so the result is reused across chunks of one stream. */
    private volatile CachedKey cachedKey;

    private AesGcmEncryptor(char[] password, List<char[]> earlier, byte[] rawKey, int iterations, int chunkSize) {
        this.password = password;
        this.earlier = earlier;
        this.rawKey = rawKey;
        this.iterations = iterations;
        this.chunkSize = chunkSize;
    }

    /** Password-based, with default PBKDF2 iterations. */
    public static AesGcmEncryptor withPassword(char[] password) {
        return withPassword(password, DEFAULT_ITERATIONS, DEFAULT_CHUNK_SIZE);
    }

    /**
     * Encrypts with {@code password}, and decrypts with it or, when it does not open an
     * artifact, with each of {@code earlier} in turn. A job whose password was changed keeps its
     * earlier ones here, so the backups made before the change still restore. List the most
     * recent first: each one tried costs a key derivation, about half a second.
     */
    public static AesGcmEncryptor withPasswords(char[] password, List<char[]> earlier) {
        AesGcmEncryptor current = withPassword(password);
        return new AesGcmEncryptor(current.password, copyOf(earlier), null, current.iterations, current.chunkSize);
    }

    /**
     * Encrypts nothing, as {@link NoEncryption} does, and decrypts with whichever of
     * {@code passwords} opens an artifact. For a job whose encryption was turned off: the backups
     * it encrypted before still need their password to restore.
     */
    public static AesGcmEncryptor decryptOnly(List<char[]> passwords) {
        if (passwords == null || passwords.isEmpty()) {
            throw new BackupException.Configuration("A decrypt-only encryptor needs at least one password");
        }
        return new AesGcmEncryptor(null, copyOf(passwords), null, DEFAULT_ITERATIONS, DEFAULT_CHUNK_SIZE);
    }

    private static List<char[]> copyOf(List<char[]> passwords) {
        if (passwords == null) {
            return List.of();
        }
        List<char[]> copies = new ArrayList<>(passwords.size());
        for (char[] each : passwords) {
            if (each == null || each.length == 0) {
                throw new BackupException.Configuration("Encryption password must not be empty");
            }
            copies.add(each.clone());
        }
        return List.copyOf(copies);
    }

    public static AesGcmEncryptor withPassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new BackupException.Configuration("Encryption password must not be empty");
        }
        return withPassword(password.toCharArray());
    }

    public static AesGcmEncryptor withPassword(char[] password, int iterations, int chunkSize) {
        if (password == null || password.length == 0) {
            throw new BackupException.Configuration("Encryption password must not be empty");
        }
        if (iterations < 10_000 || iterations > MAX_ITERATIONS) {
            throw new BackupException.Configuration(
                    "PBKDF2 iterations must be between 10000 and " + MAX_ITERATIONS + " but was " + iterations);
        }
        validateChunkSize(chunkSize);
        return new AesGcmEncryptor(password.clone(), List.of(), null, iterations, chunkSize);
    }

    /**
     * Uses a 32-byte key directly, skipping derivation. Prefer this when the key already
     * lives in a keystore or an HSM.
     */
    public static AesGcmEncryptor withKey(byte[] key256) {
        if (key256 == null || key256.length != KEY_BITS / 8) {
            throw new BackupException.Configuration(
                    "AES-256 key must be exactly 32 bytes but was "
                            + (key256 == null ? "null" : key256.length + " bytes"));
        }
        return new AesGcmEncryptor(null, List.of(), key256.clone(), 0, DEFAULT_CHUNK_SIZE);
    }

    /** Fresh random 32-byte key, for callers that will store it themselves. */
    public static byte[] generateKey() {
        byte[] key = new byte[KEY_BITS / 8];
        RANDOM.nextBytes(key);
        return key;
    }

    /**
     * What an artifact's header says about how it was encrypted, read without a key: whether it
     * needs a password or a raw key, and its format, iteration count and chunk size. Nothing
     * here is authenticated until a key opens the first chunk.
     *
     * @param iterations the PBKDF2 iteration count, or 0 for a raw key
     */
    public record Header(int formatVersion, boolean passwordBased, int iterations, int chunkSize) {
    }

    /**
     * Reads the header at the start of {@code in}, without a key. Empty when the bytes do not
     * start with this library's marker, so the artifact is not encrypted by it.
     *
     * @throws BackupException.Crypto when the marker is there but the header is corrupt or
     *         newer than this build
     */
    public static java.util.Optional<Header> readHeader(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        byte[] magic = data.readNBytes(MAGIC.length);
        if (!Arrays.equals(magic, MAGIC)) {
            return java.util.Optional.empty();
        }
        byte version = data.readByte();
        if (version != FORMAT_1 && version != FORMAT_2) {
            throw new BackupException.Crypto(
                    "Unsupported encryption format version " + version + "; this build reads "
                            + FORMAT_1 + " and " + FORMAT_2, null);
        }
        byte kdfId = data.readByte();
        if (kdfId != KDF_PBKDF2_SHA256 && kdfId != KDF_RAW) {
            throw new BackupException.Crypto(
                    "Artifact declares an unknown key derivation (" + kdfId + "); it is corrupt", null);
        }
        int storedIterations = data.readInt();
        data.skipNBytes(data.readUnsignedByte());
        data.skipNBytes(NONCE_PREFIX_BYTES);
        int storedChunkSize = data.readInt();
        return java.util.Optional.of(new Header(version, kdfId == KDF_PBKDF2_SHA256,
                kdfId == KDF_PBKDF2_SHA256 ? storedIterations : 0, storedChunkSize));
    }

    private static void validateChunkSize(int chunkSize) {
        if (chunkSize < 4096 || chunkSize > MAX_CHUNK_SIZE) {
            throw new BackupException.Configuration(
                    "Chunk size must be between 4096 and " + MAX_CHUNK_SIZE + " but was " + chunkSize);
        }
    }

    @Override
    public String id() {
        return ID;
    }

    /** False only for {@link #decryptOnly}, which writes backups unencrypted. */
    @Override
    public boolean isEnabled() {
        return password != null || rawKey != null;
    }

    @Override
    public boolean canDecrypt() {
        return true;
    }

    @Override
    public String extension() {
        return isEnabled() ? ".enc" : "";
    }

    @Override
    public OutputStream encrypt(OutputStream out) throws IOException {
        if (!isEnabled()) {
            return out;
        }
        byte[] salt = new byte[SALT_BYTES];
        byte[] noncePrefix = new byte[NONCE_PREFIX_BYTES];
        if (rawKey == null) {
            RANDOM.nextBytes(salt);
        }
        RANDOM.nextBytes(noncePrefix);

        byte[] header = buildHeader(salt, noncePrefix);
        out.write(header);

        SecretKey key = resolveKey(salt);
        return new ChunkedGcmOutputStream(out, key, noncePrefix, header, chunkSize);
    }

    @Override
    public InputStream decrypt(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);

        byte[] magic = new byte[MAGIC.length];
        data.readFully(magic);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new BackupException.Crypto(
                    "Artifact is not encrypted with this library (bad magic header)", null);
        }
        byte version = data.readByte();
        if (version != FORMAT_1 && version != FORMAT_2) {
            throw new BackupException.Crypto(
                    "Unsupported encryption format version " + version + "; this build reads "
                            + FORMAT_1 + " and " + FORMAT_2, null);
        }
        byte kdfId = data.readByte();
        if (kdfId != KDF_PBKDF2_SHA256 && kdfId != KDF_RAW) {
            throw new BackupException.Crypto(
                    "Artifact declares an unknown key derivation (" + kdfId + "); it is corrupt", null);
        }
        int storedIterations = data.readInt();
        if (kdfId == KDF_PBKDF2_SHA256 && (storedIterations < 1 || storedIterations > MAX_ITERATIONS)) {
            throw new BackupException.Crypto(
                    "Artifact declares an implausible iteration count (" + storedIterations + "); it is corrupt",
                    null);
        }
        int saltLen = data.readUnsignedByte();
        byte[] salt = new byte[saltLen];
        data.readFully(salt);
        byte[] noncePrefix = new byte[NONCE_PREFIX_BYTES];
        data.readFully(noncePrefix);
        int storedChunkSize = data.readInt();
        if (storedChunkSize < 1 || storedChunkSize > MAX_CHUNK_SIZE) {
            throw new BackupException.Crypto(
                    "Artifact declares an implausible chunk size (" + storedChunkSize + "); it is corrupt", null);
        }

        if (kdfId == KDF_RAW && rawKey == null) {
            throw new BackupException.Crypto(
                    "Artifact was encrypted with a raw key but a password was supplied", null);
        }
        if (kdfId == KDF_PBKDF2_SHA256 && rawKey != null) {
            throw new BackupException.Crypto(
                    "Artifact was encrypted with a password but a raw key was supplied", null);
        }

        // Re-derive using the iteration count recorded in the artifact, not the current
        // configuration, so raising the default later does not orphan old backups.
        List<Supplier<SecretKey>> keys = candidateKeys(salt, storedIterations);
        byte[] header = rebuildHeader(version, kdfId, storedIterations, salt, noncePrefix, storedChunkSize);

        return new ChunkedGcmInputStream(data, keys, noncePrefix, header, storedChunkSize, version);
    }

    /**
     * The keys to try on the first chunk, each derived only when the one before it failed, so
     * the usual case, the current password, costs one derivation.
     */
    private List<Supplier<SecretKey>> candidateKeys(byte[] salt, int storedIterations) {
        if (rawKey != null) {
            return List.of(() -> new SecretKeySpec(rawKey, "AES"));
        }
        List<Supplier<SecretKey>> keys = new ArrayList<>(earlier.size() + 1);
        if (password != null) {
            keys.add(() -> deriveKey(password, salt, storedIterations));
        }
        for (char[] each : earlier) {
            keys.add(() -> deriveKey(each, salt, storedIterations));
        }
        return keys;
    }

    private byte[] buildHeader(byte[] salt, byte[] noncePrefix) throws IOException {
        byte kdfId = rawKey != null ? KDF_RAW : KDF_PBKDF2_SHA256;
        int effectiveIterations = rawKey != null ? 0 : iterations;
        return rebuildHeader(WRITTEN_FORMAT, kdfId, effectiveIterations, salt, noncePrefix, chunkSize);
    }

    private byte[] rebuildHeader(byte version, byte kdfId, int iterationCount, byte[] salt,
                                 byte[] noncePrefix, int size) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(64);
        DataOutputStream out = new DataOutputStream(buffer);
        out.write(MAGIC);
        out.writeByte(version);
        out.writeByte(kdfId);
        out.writeInt(iterationCount);
        out.writeByte(salt.length);
        out.write(salt);
        out.write(noncePrefix);
        out.writeInt(size);
        out.flush();
        return buffer.toByteArray();
    }

    private SecretKey resolveKey(byte[] salt) {
        if (rawKey != null) {
            return new SecretKeySpec(rawKey, "AES");
        }
        return deriveKey(password, salt, iterations);
    }

    private SecretKey deriveKey(char[] secret, byte[] salt, int iterationCount) {
        CachedKey cached = cachedKey;
        if (cached != null && cached.matches(secret, salt, iterationCount)) {
            return cached.key();
        }
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            PBEKeySpec spec = new PBEKeySpec(secret, salt, iterationCount, KEY_BITS);
            try {
                SecretKey derived = new SecretKeySpec(factory.generateSecret(spec).getEncoded(), "AES");
                cachedKey = new CachedKey(secret, salt.clone(), iterationCount, derived);
                return derived;
            } finally {
                spec.clearPassword();
            }
        } catch (GeneralSecurityException e) {
            throw new BackupException.Crypto("Could not derive encryption key", e);
        }
    }

    /** {@code secret} is compared by identity: it is one of this encryptor's own arrays. */
    private record CachedKey(char[] secret, byte[] salt, int iterations, SecretKey key) {
        boolean matches(char[] otherSecret, byte[] otherSalt, int otherIterations) {
            return secret == otherSecret && iterations == otherIterations && Arrays.equals(salt, otherSalt);
        }
    }

    private static byte[] nonceFor(byte[] prefix, int chunkIndex) {
        byte[] nonce = new byte[NONCE_BYTES];
        System.arraycopy(prefix, 0, nonce, 0, NONCE_PREFIX_BYTES);
        nonce[8] = (byte) (chunkIndex >>> 24);
        nonce[9] = (byte) (chunkIndex >>> 16);
        nonce[10] = (byte) (chunkIndex >>> 8);
        nonce[11] = (byte) chunkIndex;
        return nonce;
    }

    /** Format 1: the header and the chunk index. */
    private static byte[] aadFor(byte[] header, int chunkIndex) {
        byte[] aad = Arrays.copyOf(header, header.length + 4);
        aad[header.length] = (byte) (chunkIndex >>> 24);
        aad[header.length + 1] = (byte) (chunkIndex >>> 16);
        aad[header.length + 2] = (byte) (chunkIndex >>> 8);
        aad[header.length + 3] = (byte) chunkIndex;
        return aad;
    }

    /** Format 2: the header, the chunk index and whether this is the last chunk. */
    private static byte[] aadFor(byte[] header, int chunkIndex, boolean last) {
        byte[] aad = Arrays.copyOf(aadFor(header, chunkIndex), header.length + 5);
        aad[header.length + 4] = (byte) (last ? 1 : 0);
        return aad;
    }

    /**
     * Buffers plaintext up to the chunk size and seals each full chunk as not-last. Closing seals
     * whatever remains, possibly nothing, as the last chunk.
     */
    private static final class ChunkedGcmOutputStream extends OutputStream {

        private final OutputStream out;
        private final SecretKey key;
        private final byte[] noncePrefix;
        private final byte[] header;
        private final byte[] buffer;
        private final Cipher cipher;

        private int position;
        private int chunkIndex;
        private boolean closed;

        ChunkedGcmOutputStream(OutputStream out, SecretKey key, byte[] noncePrefix,
                               byte[] header, int chunkSize) {
            this.out = out;
            this.key = key;
            this.noncePrefix = noncePrefix;
            this.header = header;
            this.buffer = new byte[chunkSize];
            try {
                this.cipher = Cipher.getInstance("AES/GCM/NoPadding");
            } catch (GeneralSecurityException e) {
                throw new BackupException.Crypto("AES/GCM is unavailable in this JVM", e);
            }
        }

        @Override
        public void write(int b) throws IOException {
            ensureOpen();
            buffer[position++] = (byte) b;
            if (position == buffer.length) {
                sealChunk(false);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            ensureOpen();
            java.util.Objects.checkFromIndexSize(off, len, b.length);
            int remaining = len;
            int offset = off;
            while (remaining > 0) {
                int room = buffer.length - position;
                int take = Math.min(room, remaining);
                System.arraycopy(b, offset, buffer, position, take);
                position += take;
                offset += take;
                remaining -= take;
                if (position == buffer.length) {
                    sealChunk(false);
                }
            }
        }

        private void sealChunk(boolean last) throws IOException {
            try {
                cipher.init(Cipher.ENCRYPT_MODE, key,
                        new GCMParameterSpec(TAG_BITS, nonceFor(noncePrefix, chunkIndex)));
                cipher.updateAAD(aadFor(header, chunkIndex, last));
                byte[] sealed = cipher.doFinal(buffer, 0, position);

                out.write(last ? 1 : 0);
                writeInt(out, sealed.length);
                out.write(sealed);
            } catch (GeneralSecurityException e) {
                throw new BackupException.Crypto("Failed to encrypt chunk " + chunkIndex, e);
            }
            chunkIndex++;
            position = 0;
        }

        private void ensureOpen() throws IOException {
            if (closed) {
                throw new IOException("Stream is closed");
            }
        }

        @Override
        public void flush() throws IOException {
            // A partial chunk cannot be emitted without ending it, so only the sink is flushed.
            out.flush();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            try {
                // Always written, even with nothing left in the buffer: the authenticated last
                // flag is what tells a complete file from one cut at a chunk boundary.
                sealChunk(true);
                out.flush();
            } finally {
                closed = true;
                Arrays.fill(buffer, (byte) 0);
                out.close();
            }
        }

        private static void writeInt(OutputStream out, int value) throws IOException {
            out.write((value >>> 24) & 0xFF);
            out.write((value >>> 16) & 0xFF);
            out.write((value >>> 8) & 0xFF);
            out.write(value & 0xFF);
        }
    }

    /**
     * Reads one sealed chunk at a time and serves its verified plaintext. The first chunk picks
     * the key: the first candidate whose tag it passes opens every chunk after it.
     */
    private static final class ChunkedGcmInputStream extends InputStream {

        private final DataInputStream in;
        private final List<Supplier<SecretKey>> candidates;
        /** Null until the first chunk has been opened. */
        private SecretKey key;
        private final byte[] noncePrefix;
        private final byte[] header;
        private final int maxCipherLength;
        private final byte version;
        private final Cipher cipher;

        private byte[] plain = new byte[0];
        private int position;
        private int chunkIndex;
        private boolean finished;

        ChunkedGcmInputStream(DataInputStream in, List<Supplier<SecretKey>> candidates, byte[] noncePrefix,
                              byte[] header, int chunkSize, byte version) {
            this.in = in;
            this.candidates = candidates;
            this.noncePrefix = noncePrefix;
            this.header = header;
            this.maxCipherLength = chunkSize + TAG_BYTES;
            this.version = version;
            try {
                this.cipher = Cipher.getInstance("AES/GCM/NoPadding");
            } catch (GeneralSecurityException e) {
                throw new BackupException.Crypto("AES/GCM is unavailable in this JVM", e);
            }
        }

        @Override
        public int read() throws IOException {
            if (!ensureAvailable()) {
                return -1;
            }
            return plain[position++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            java.util.Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            if (!ensureAvailable()) {
                return -1;
            }
            int take = Math.min(len, plain.length - position);
            System.arraycopy(plain, position, b, off, take);
            position += take;
            return take;
        }

        @Override
        public int available() {
            return plain.length - position;
        }

        private boolean ensureAvailable() throws IOException {
            while (position >= plain.length) {
                if (finished) {
                    return false;
                }
                readNextChunk();
            }
            return true;
        }

        private void readNextChunk() throws IOException {
            if (version == FORMAT_1) {
                readNextFormat1Chunk();
            } else {
                readNextFormat2Chunk();
            }
        }

        private void readNextFormat1Chunk() throws IOException {
            int cipherLength;
            try {
                cipherLength = in.readInt();
            } catch (EOFException e) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is truncated: the end-of-stream marker is missing", e);
            }

            if (cipherLength == 0) {
                finished = true;
                plain = new byte[0];
                position = 0;
                return;
            }
            if (cipherLength < TAG_BYTES || cipherLength > maxCipherLength) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is corrupt: chunk " + chunkIndex
                                + " declares an invalid length of " + cipherLength, null);
            }
            open(readSealed(cipherLength), aadFor(header, chunkIndex));
        }

        private void readNextFormat2Chunk() throws IOException {
            int flag = in.read();
            if (flag == -1) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is truncated: its last chunk is missing", null);
            }
            if (flag != 0 && flag != 1) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is corrupt: chunk " + chunkIndex + " has an invalid flag", null);
            }
            boolean last = flag == 1;
            int cipherLength;
            try {
                cipherLength = in.readInt();
            } catch (EOFException e) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is truncated inside chunk " + chunkIndex, e);
            }
            // Every chunk but the last holds exactly one chunk of plaintext.
            boolean plausible = last
                    ? cipherLength >= TAG_BYTES && cipherLength <= maxCipherLength
                    : cipherLength == maxCipherLength;
            if (!plausible) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is corrupt: chunk " + chunkIndex
                                + " declares an invalid length of " + cipherLength, null);
            }
            open(readSealed(cipherLength), aadFor(header, chunkIndex, last));

            if (last) {
                finished = true;
                if (in.read() != -1) {
                    throw new BackupException.Crypto(
                            "Encrypted artifact is corrupt: it has data after the last chunk", null);
                }
            }
        }

        private byte[] readSealed(int cipherLength) throws IOException {
            byte[] sealed = new byte[cipherLength];
            try {
                in.readFully(sealed);
            } catch (EOFException e) {
                throw new BackupException.Crypto(
                        "Encrypted artifact is truncated inside chunk " + chunkIndex, e);
            }
            return sealed;
        }

        private void open(byte[] sealed, byte[] aad) {
            if (key == null) {
                openFirst(sealed, aad);
                return;
            }
            try {
                plain = decrypt(key, sealed, aad);
                position = 0;
                chunkIndex++;
            } catch (AEADBadTagException e) {
                throw new BackupException.Crypto(
                        "Decryption failed at chunk " + chunkIndex
                                + ". The password is wrong or the artifact has been altered.", e);
            } catch (GeneralSecurityException e) {
                throw new BackupException.Crypto("Failed to decrypt chunk " + chunkIndex, e);
            }
        }

        /** Tries each candidate key on the first chunk; a wrong one fails its tag. */
        private void openFirst(byte[] sealed, byte[] aad) {
            AEADBadTagException refused = null;
            for (Supplier<SecretKey> candidate : candidates) {
                SecretKey tried = candidate.get();
                try {
                    plain = decrypt(tried, sealed, aad);
                } catch (AEADBadTagException e) {
                    refused = e;
                    continue;
                } catch (GeneralSecurityException e) {
                    throw new BackupException.Crypto("Failed to decrypt chunk " + chunkIndex, e);
                }
                key = tried;
                position = 0;
                chunkIndex++;
                return;
            }
            String which = candidates.size() > 1
                    ? "None of the " + candidates.size() + " passwords opens it, or"
                    : "The password is wrong or";
            throw new BackupException.Crypto("Decryption failed at chunk " + chunkIndex + ". " + which
                    + " the artifact has been altered.", refused);
        }

        private byte[] decrypt(SecretKey with, byte[] sealed, byte[] aad) throws GeneralSecurityException {
            cipher.init(Cipher.DECRYPT_MODE, with, new GCMParameterSpec(TAG_BITS, nonceFor(noncePrefix, chunkIndex)));
            cipher.updateAAD(aad);
            return cipher.doFinal(sealed);
        }

        @Override
        public void close() throws IOException {
            Arrays.fill(plain, (byte) 0);
            in.close();
        }
    }
}
