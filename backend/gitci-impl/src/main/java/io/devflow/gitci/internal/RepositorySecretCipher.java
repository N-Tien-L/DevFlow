package io.devflow.gitci.internal;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Generates and encrypts per-repository GitHub webhook secrets.
 *
 * <p>Envelope format: {@code v1:<keyVersion>:<base64url(nonce || ciphertext+tag)>}. A fresh 96-bit
 * nonce is used for every write, the authentication tag is 128 bits, and the repository UUID is the
 * associated data so an envelope cannot be moved to another repository. Plaintext never reaches
 * persistence and decrypted keys are never cached.
 */
@Component
class RepositorySecretCipher {
    private static final String PREFIX = "v1";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;
    private static final int SECRET_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RepositorySecretProperties properties;

    RepositorySecretCipher(RepositorySecretProperties properties) {
        this.properties = properties;
    }

    boolean available() {
        return parseKey(properties.getKey()) != null && properties.getCurrentKeyVersion() >= 1;
    }

    /** 256-bit webhook-compatible secret, base64url without padding. */
    static String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    String encrypt(UUID repositoryId, String secret) {
        if (repositoryId == null || secret == null || secret.isBlank()) {
            throw new RepositorySecretException("Secret encryption input is invalid");
        }
        byte[] key = parseKey(properties.getKey());
        if (key == null) {
            throw new RepositorySecretException("Repository secret encryption key is unavailable");
        }
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(repositoryId));
            byte[] sealed = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            ByteBuffer envelope = ByteBuffer.allocate(nonce.length + sealed.length);
            envelope.put(nonce).put(sealed);
            return PREFIX + ":" + keyVersion() + ":"
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(envelope.array());
        } catch (GeneralSecurityException ex) {
            throw new RepositorySecretException("Secret encryption failed", ex);
        }
    }

    String decrypt(UUID repositoryId, String envelope) {
        if (repositoryId == null || envelope == null || envelope.isBlank()) {
            throw new RepositorySecretException("Secret ciphertext is invalid");
        }
        String[] parts = envelope.split(":", 3);
        if (parts.length != 3 || !PREFIX.equals(parts[0])) {
            throw new RepositorySecretException("Secret ciphertext has an unsupported version");
        }
        int version;
        try {
            version = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            throw new RepositorySecretException("Secret ciphertext has an invalid key version");
        }
        if (version != keyVersion()) {
            throw new RepositorySecretException("Secret ciphertext uses an unavailable key version");
        }
        byte[] key = parseKey(properties.getKey());
        if (key == null) {
            throw new RepositorySecretException("Repository secret encryption key is unavailable");
        }
        try {
            byte[] raw = Base64.getUrlDecoder().decode(parts[2]);
            // The JDK decoder ignores non-zero trailing pad bits and accepts '=' padding, so several strings
            // decode to the same bytes. Accept only the exact form encrypt() writes: one encoding per envelope.
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(parts[2])) {
                throw new RepositorySecretException("Secret ciphertext encoding is invalid");
            }
            if (raw.length <= NONCE_BYTES) throw new RepositorySecretException("Secret ciphertext is truncated");
            byte[] nonce = new byte[NONCE_BYTES];
            System.arraycopy(raw, 0, nonce, 0, NONCE_BYTES);
            byte[] sealed = new byte[raw.length - NONCE_BYTES];
            System.arraycopy(raw, NONCE_BYTES, sealed, 0, sealed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(repositoryId));
            byte[] plain = cipher.doFinal(sealed);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (RepositorySecretException ex) {
            throw ex;
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new RepositorySecretException("Secret decryption failed", ex);
        }
    }

    int keyVersion() {
        int version = properties.getCurrentKeyVersion();
        if (version < 1) {
            throw new RepositorySecretException("Repository secret key version is invalid");
        }
        return version;
    }

    private static byte[] aad(UUID repositoryId) {
        return repositoryId.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] parseKey(String configured) {
        if (configured == null || configured.isBlank()) return null;
        String trimmed = configured.trim();
        byte[] decoded = null;
        try {
            decoded = Base64.getDecoder().decode(trimmed);
        } catch (IllegalArgumentException ignored) {
            try {
                decoded = Base64.getUrlDecoder().decode(trimmed);
            } catch (IllegalArgumentException alsoInvalid) {
                return null;
            }
        }
        return decoded != null && decoded.length == KEY_BYTES ? decoded : null;
    }
}