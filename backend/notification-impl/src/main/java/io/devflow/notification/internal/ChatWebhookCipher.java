package io.devflow.notification.internal;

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
 * Encrypts workspace chat webhook URLs, which are credentials (design D5).
 *
 * <p>Envelope format: {@code v1:<keyVersion>:<base64url(nonce || ciphertext+tag)>}. A fresh 96-bit nonce
 * is used for every write, the authentication tag is 128 bits, and {@code workspaceId + ":" + webhookId}
 * is the associated data so an envelope cannot be replayed against another workspace or destination.
 * Plaintext never reaches persistence and decrypted URLs are never cached.
 *
 * <p>This intentionally mirrors {@code gitci-impl/.../RepositorySecretCipher.java}: the module boundary
 * rules forbid importing another module's {@code internal} package, so the pattern is duplicated locally
 * for a future extraction ticket. Failure messages never contain the URL, the envelope or the key.
 */
@Component
class ChatWebhookCipher {
    private static final String PREFIX = "v1";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final NotificationWebhookProperties properties;

    ChatWebhookCipher(NotificationWebhookProperties properties) {
        this.properties = properties;
    }

    boolean available() {
        return parseKey(properties.getKey()) != null && properties.getCurrentKeyVersion() >= 1;
    }

    String encrypt(UUID workspaceId, UUID webhookId, String url) {
        if (workspaceId == null || webhookId == null || url == null || url.isBlank()) {
            throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL encryption input is invalid.");
        }
        byte[] key = parseKey(properties.getKey());
        if (key == null) {
            throw unavailable();
        }
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(workspaceId, webhookId));
            byte[] sealed = cipher.doFinal(url.getBytes(StandardCharsets.UTF_8));
            ByteBuffer envelope = ByteBuffer.allocate(nonce.length + sealed.length);
            envelope.put(nonce).put(sealed);
            return PREFIX + ":" + keyVersion() + ":"
                    + Base64.getUrlEncoder().withoutPadding().encodeToString(envelope.array());
        } catch (GeneralSecurityException ex) {
            throw new ChatWebhookException(500, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL encryption failed.");
        }
    }

    String decrypt(UUID workspaceId, UUID webhookId, String envelope) {
        if (workspaceId == null || webhookId == null || envelope == null || envelope.isBlank()) {
            throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL ciphertext is invalid.");
        }
        String[] parts = envelope.split(":", 3);
        if (parts.length != 3 || !PREFIX.equals(parts[0])) {
            throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL ciphertext has an unsupported version.");
        }
        int version;
        try {
            version = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ex) {
            throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL ciphertext has an invalid key version.");
        }
        if (version != keyVersion()) {
            throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL ciphertext uses an unavailable key version.");
        }
        byte[] key = parseKey(properties.getKey());
        if (key == null) {
            throw unavailable();
        }
        try {
            byte[] raw = Base64.getUrlDecoder().decode(parts[2]);
            if (raw.length <= NONCE_BYTES) {
                throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                        "Webhook URL ciphertext is truncated.");
            }
            byte[] nonce = new byte[NONCE_BYTES];
            System.arraycopy(raw, 0, nonce, 0, NONCE_BYTES);
            byte[] sealed = new byte[raw.length - NONCE_BYTES];
            System.arraycopy(raw, NONCE_BYTES, sealed, 0, sealed.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(workspaceId, webhookId));
            byte[] plain = cipher.doFinal(sealed);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (ChatWebhookException ex) {
            throw ex;
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new ChatWebhookException(400, ChatWebhookException.SECRET_UNREADABLE,
                    "Webhook URL decryption failed.");
        }
    }

    int keyVersion() {
        int version = properties.getCurrentKeyVersion();
        if (version < 1) {
            throw new ChatWebhookException(503, ChatWebhookException.SECRET_UNAVAILABLE,
                    "Webhook URL encryption key version is invalid.");
        }
        return version;
    }

    private static ChatWebhookException unavailable() {
        return new ChatWebhookException(503, ChatWebhookException.SECRET_UNAVAILABLE,
                "Webhook URL storage is unavailable.");
    }

    private static byte[] aad(UUID workspaceId, UUID webhookId) {
        return (workspaceId + ":" + webhookId).getBytes(StandardCharsets.UTF_8);
    }

    /** Decodes a base64 (standard or URL-safe) 256-bit key; {@code null} when absent or malformed. */
    static byte[] parseKey(String configured) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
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
