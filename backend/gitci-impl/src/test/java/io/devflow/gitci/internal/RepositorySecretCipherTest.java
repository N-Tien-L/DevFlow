package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RepositorySecretCipherTest {
    private static final String KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final UUID REPOSITORY = UUID.fromString("c0580000-0000-4000-8000-000000000001");

    private static RepositorySecretCipher cipher(String key) {
        RepositorySecretProperties properties = new RepositorySecretProperties();
        properties.setKey(key);
        return new RepositorySecretCipher(properties);
    }

    @Test
    void roundTripsAndNeverStoresPlaintext() {
        RepositorySecretCipher cipher = cipher(KEY);
        String secret = RepositorySecretCipher.generateSecret();

        String envelope = cipher.encrypt(REPOSITORY, secret);

        assertThat(secret).matches("^[A-Za-z0-9_-]{43}$");
        assertThat(envelope).startsWith("v1:1:").doesNotContain(secret);
        assertThat(cipher.decrypt(REPOSITORY, envelope)).isEqualTo(secret);
    }

    @Test
    void usesAFreshNonceForEveryWrite() {
        RepositorySecretCipher cipher = cipher(KEY);
        String secret = RepositorySecretCipher.generateSecret();
        Set<String> envelopes = new HashSet<>();
        for (int i = 0; i < 25; i++) {
            envelopes.add(cipher.encrypt(REPOSITORY, secret));
        }
        assertThat(envelopes).hasSize(25);
    }

    @Test
    void rejectsTamperedCiphertextAndForeignAssociatedData() {
        RepositorySecretCipher cipher = cipher(KEY);
        String envelope = cipher.encrypt(REPOSITORY, RepositorySecretCipher.generateSecret());
        UUID foreign = UUID.fromString("c0580000-0000-4000-8000-000000000002");

        assertThatThrownBy(() -> cipher.decrypt(foreign, envelope))
                .isInstanceOf(RepositorySecretException.class);

        // Flip real bits of the nonce, the ciphertext and the authentication tag (not base64 characters,
        // whose low bits can be unused padding that decodes to the same bytes).
        byte[] raw = Base64.getUrlDecoder().decode(envelope.split(":", 3)[2]);
        for (int index : new int[] {0, 12, raw.length - 1}) {
            byte[] tampered = raw.clone();
            tampered[index] ^= 0x01;
            String forged = "v1:1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(tampered);
            assertThatThrownBy(() -> cipher.decrypt(REPOSITORY, forged))
                    .isInstanceOf(RepositorySecretException.class);
        }
    }

    @Test
    void rejectsNonCanonicalBase64ThatDecodesToTheSameBytes() {
        RepositorySecretCipher cipher = cipher(KEY);
        String envelope = cipher.encrypt(REPOSITORY, RepositorySecretCipher.generateSecret());
        String payload = envelope.split(":", 3)[2];
        // A 43-char secret seals to 71 bytes, so the last base64url character carries 2 unused low bits.
        assertThat(payload.length() % 4).isEqualTo(3);

        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        int last = alphabet.indexOf(payload.charAt(payload.length() - 1));
        String padBitSet = payload.substring(0, payload.length() - 1) + alphabet.charAt(last ^ 0x01);
        assertThat(Base64.getUrlDecoder().decode(padBitSet)).isEqualTo(Base64.getUrlDecoder().decode(payload));

        assertThatThrownBy(() -> cipher.decrypt(REPOSITORY, "v1:1:" + padBitSet))
                .isInstanceOf(RepositorySecretException.class);
        assertThatThrownBy(() -> cipher.decrypt(REPOSITORY, envelope + "="))
                .isInstanceOf(RepositorySecretException.class);
        assertThat(cipher.decrypt(REPOSITORY, envelope)).isNotBlank();
    }

    @Test
    void failsClosedWithoutAValid256BitKey() {
        RepositorySecretCipher absent = cipher(null);
        assertThat(absent.available()).isFalse();
        assertThatThrownBy(() -> absent.encrypt(REPOSITORY, "secret"))
                .isInstanceOf(RepositorySecretException.class);
        assertThatThrownBy(() -> absent.decrypt(REPOSITORY, "v1:1:abc"))
                .isInstanceOf(RepositorySecretException.class);

        RepositorySecretCipher shortKey = cipher(Base64.getEncoder().encodeToString(new byte[16]));
        assertThat(shortKey.available()).isFalse();
    }
}