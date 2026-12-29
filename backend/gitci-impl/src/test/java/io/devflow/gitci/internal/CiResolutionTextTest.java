package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class CiResolutionTextTest {
    private static final String TOKEN = "ghp_" + "a1B2c3D4e5".repeat(4);

    @ParameterizedTest
    @ValueSource(strings = {
            "ghp_a1B2c3D4e5a1B2c3D4e5a1B2c3D4e5a1B2c3D4e5",
            "password=canary-value",
            "db.password: 'canary-value with spaces'",
            "-----BEGIN RSA PRIVATE KEY-----\ncanary-value\n-----END RSA PRIVATE KEY-----",
            "-----BEGIN PRIVATE KEY-----\ncanary-value without an end",
            "canary-value@example.com",
            "https://bucket.example.com/log.zip?signature=canary-value",
            "https://user:canary-value@example.com/log",
            "Authorization: Bearer canary-value-123456"})
    void removesSecretsAndKeepsTheRest(String secret) {
        String clean = CiResolutionText.clean("Set Java 21 in the workflow.\n" + secret);

        assertThat(clean).startsWith("Set Java 21 in the workflow.\n[redacted")
                .doesNotContain("canary-value", "a1B2c3D4e5", "PRIVATE KEY", "signature", "user:");
    }

    @Test
    void removesControlCharactersAndKeepsLinesMarkupAndVietnamese() {
        assertThat(CiResolutionText.clean("  \u001b[31mĐặt Java 21\u001b[0m\u0000\u202e\r\n<b>rồi chạy lại</b> [x](https://a.example/b)\n "))
                .isEqualTo("Đặt Java 21\n<b>rồi chạy lại</b> [x](https://a.example/b)");
    }

    @Test
    void countsCharactersAfterCleaning() {
        String key = "-----BEGIN PRIVATE KEY-----\n" + "k".repeat(3_000) + "\n-----END PRIVATE KEY-----";
        assertThat(CiResolutionText.clean("Rotate the key. " + key)).isEqualTo("Rotate the key. [redacted]");
        assertThat(CiResolutionText.clean("  1234567890  ")).isEqualTo("1234567890");
        assertThat(CiResolutionText.clean("🔧".repeat(999) + "a").codePointCount(0, 1_999)).isEqualTo(1_000);
        assertUnusable(" 123456789 ");
        assertUnusable("a".repeat(1_001));
        assertUnusable("a".repeat(100_000));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " \n\t            ", "\u0000\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\u000b\u000c",
            "password=canary-value", "password=canary-value, someone@example.com!",
            "https://bucket.example.com/log.zip?signature=canary-value", "...........----------"})
    void refusesATextWithNothingToRead(String raw) {
        assertUnusable(raw);
    }

    @Test
    void refusesATextOfNothingButTokens() {
        assertUnusable(TOKEN + " " + TOKEN);
    }

    private static void assertUnusable(String raw) {
        assertThatThrownBy(() -> CiResolutionText.clean(raw)).isInstanceOfSatisfying(GitCiReadException.class, refused -> {
            assertThat(refused.code()).isEqualTo("VALIDATION_FAILED");
            assertThat(refused.getMessage()).doesNotContain("canary-value", "example.com");
        });
    }
}
