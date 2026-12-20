package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.support.AuthMetrics;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.ProviderException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class MfaSeedProtection {

    private static final Logger log = LoggerFactory.getLogger(MfaSeedProtection.class);
    private static final byte FORMAT_VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int HEADER_BYTES = 1 + NONCE_BYTES;
    private static final Pattern KEY_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    enum Purpose { PENDING, ACTIVE }

    record ProtectedSeed(String keyId, byte[] ciphertext) {}

    private final String activeKey;
    private final Map<String, SecretKey> keys;
    private final MfaEntropy entropy;
    private final AuthMetrics metrics;
    private final boolean ready;

    MfaSeedProtection(@Value("${devflow.auth.mfa.active-key:}") String activeKey,
                      @Value("${devflow.auth.mfa.keys:}") String configuredKeys, MfaEntropy entropy,
                      AuthMetrics metrics) {
        this.activeKey = activeKey;
        this.keys = parseKeys(configuredKeys);
        this.entropy = entropy;
        this.metrics = metrics;
        this.ready = checkConfiguration(configuredKeys);
    }

    boolean isReady() {
        return ready;
    }

    boolean hasKey(String keyId) {
        return keys.containsKey(keyId);
    }

    void requireReady() {
        if (!isReady()) {
            throw MfaProblems.unavailable();
        }
    }

    ProtectedSeed encrypt(UUID owner, Purpose purpose, byte[] seed) {
        requireReady();
        try {
            byte[] nonce = entropy.bytes(NONCE_BYTES);
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, activeKey, owner, purpose, nonce).doFinal(seed);
            byte[] ciphertext = new byte[HEADER_BYTES + encrypted.length];
            ciphertext[0] = FORMAT_VERSION;
            System.arraycopy(nonce, 0, ciphertext, 1, NONCE_BYTES);
            System.arraycopy(encrypted, 0, ciphertext, HEADER_BYTES, encrypted.length);
            return new ProtectedSeed(activeKey, ciphertext);
        } catch (GeneralSecurityException | ProviderException | AuthProblemException failure) {
            reportFailure("encryption_failed");
            throw MfaProblems.unavailable();
        }
    }

    byte[] decrypt(UUID owner, Purpose purpose, ProtectedSeed protectedSeed) {
        requireReady();
        byte[] ciphertext = protectedSeed.ciphertext();
        if (ciphertext.length != HEADER_BYTES + MfaTotp.SEED_BYTES + TAG_BITS / Byte.SIZE
                || ciphertext[0] != FORMAT_VERSION) {
            reportFailure("ciphertext_invalid");
            throw MfaProblems.unavailable();
        }
        if (!keys.containsKey(protectedSeed.keyId())) {
            reportFailure("retained_key_missing");
            throw MfaProblems.unavailable();
        }
        byte[] nonce = Arrays.copyOfRange(ciphertext, 1, HEADER_BYTES);
        try {
            return cipher(Cipher.DECRYPT_MODE, protectedSeed.keyId(), owner, purpose, nonce)
                    .doFinal(ciphertext, HEADER_BYTES, ciphertext.length - HEADER_BYTES);
        } catch (GeneralSecurityException | ProviderException failure) {
            reportFailure("decryption_failed");
            throw MfaProblems.unavailable();
        }
    }

    private boolean checkConfiguration(String configuredKeys) {
        if (configuredKeys.isBlank() || activeKey.isBlank()) {
            reportFailure("configuration_missing");
        } else if (keys.isEmpty()) {
            reportFailure("keyring_invalid");
        } else if (!keys.containsKey(activeKey)) {
            reportFailure("active_key_missing");
        } else {
            try {
                // Exercise the configured key and cryptography provider before serving MFA.
                byte[] nonce = entropy.bytes(NONCE_BYTES);
                cipher(Cipher.ENCRYPT_MODE, activeKey, new UUID(0, 0), Purpose.ACTIVE, nonce).doFinal();
                return true;
            } catch (GeneralSecurityException | ProviderException | AuthProblemException failure) {
                reportFailure("active_key_unusable");
            }
        }
        return false;
    }

    private void reportFailure(String reason) {
        metrics.mfaSeedProtectionFailure(reason);
        log.warn("MFA seed protection unavailable reason={} correlationId={}", reason, MDC.get("correlationId"));
    }

    private Cipher cipher(int mode, String keyId, UUID owner, Purpose purpose, byte[] nonce)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, keys.get(keyId), new GCMParameterSpec(TAG_BITS, nonce));
        String context = "devflow:mfa:seed:" + FORMAT_VERSION + ":" + purpose + ":" + owner + ":" + keyId;
        cipher.updateAAD(context.getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }

    private static Map<String, SecretKey> parseKeys(String config) {
        if (config.isBlank()) {
            return Map.of();
        }
        Map<String, SecretKey> parsed = new HashMap<>();
        try {
            for (String entry : config.split(",", -1)) {
                String[] pair = entry.strip().split("=", 2);
                if (pair.length != 2 || !KEY_ID.matcher(pair[0]).matches() || parsed.containsKey(pair[0])) {
                    return Map.of();
                }
                byte[] key = Base64.getDecoder().decode(pair[1]);
                try {
                    if (key.length != 32) {
                        return Map.of();
                    }
                    parsed.put(pair[0], new SecretKeySpec(key, "AES"));
                } finally {
                    Arrays.fill(key, (byte) 0);
                }
            }
        } catch (IllegalArgumentException malformed) {
            return Map.of();
        }
        return Map.copyOf(parsed);
    }
}
