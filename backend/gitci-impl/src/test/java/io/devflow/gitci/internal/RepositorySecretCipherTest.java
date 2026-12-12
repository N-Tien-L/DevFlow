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

        String[] parts = envelope.split(":", 3);
        char last = parts[2].charAt(parts[2].length() - 1);
        char flipped = last == 'A' ? 'B' : 'A';
        String tampered = "v1:1:" + parts[2].substring(0, parts[2].length() - 1) + flipped;
        assertThatThrownBy(() -> cipher.decrypt(REPOSITORY, tampered))
                .isInstanceOf(RepositorySecretException.class);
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