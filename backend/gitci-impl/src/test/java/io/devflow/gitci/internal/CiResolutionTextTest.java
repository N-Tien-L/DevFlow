package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.List;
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

    @ParameterizedTest
    @ValueSource(strings = {
            "**password**: canary-value",
            "**password** : canary-value",
            "`DB_PASSWORD`: canary-value",
            "**Password:** canary-value",
            "__password__ = canary-value",
            "_password_: _canary-value_",
            "**password: canary-value**",
            "`password: canary-value`",
            "password: `canary-value with spaces`",
            "password: **\"canary-value with spaces\"**",
            "***api_key***: **canary-value**",
            "\"password\": \"canary-value\"",
            "**token**: Bearer canary-value-123456",
            "**Cookie**: session=canary-value; other=canary-value",
            "**private_key**: -----BEGIN PRIVATE KEY-----\ncanary-value\n-----END PRIVATE KEY-----",
            "_ghp_a1B2c3D4e5a1B2c3D4e5a1B2c3D4e5a1B2c3D4e5_",
            "**ghp_a1B2c3D4e5a1B2c3D4e5a1B2c3D4e5a1B2c3D4e5**",
            "__eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJjYW5hcnkifQ.a1B2c3D4e5a1B2c3D4e5",
            "Mật khẩu: canary-value",
            "**Mật khẩu**: canary-value",
            "MẬT KHẨU của máy chủ = canary-value",
            "Ma\u0302\u0323t kha\u0302\u0309u: canary-value",
            "mat khau DB: canary-value",
            "https://hooks.slack.com/services/T0/B0/canary-value",
            "hooks.slack.com/services/T0/B0/canary-value",
            "https://discord.com/api/webhooks/123/canary-value",
            "https://ptb.discordapp.com/api/v10/webhooks/123/canary-value"})
    void removesWhatPeopleWriteWithMarkupInVietnameseAndAsWebhook(String secret) {
        assertThat(CiResolutionText.clean("Set Java 21 in the workflow.\n" + secret + "\nRun it again."))
                .startsWith("Set Java 21 in the workflow.\n").endsWith("\nRun it again.").contains("[redacted")
                .doesNotContain("canary-value", "a1B2c3D4e5", "PRIVATE KEY", "with spaces", "session");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "**Note:** the password had expired, so I made a new one.",
            "Đổi mật khẩu rồi chạy lại, xem `README.md`: mục 3.",
            "The file `setup-java`: use version **21**.",
            "See https://discord.com/channels/1/2 and https://slack.com/help",
            "Mật khẩu đã hết hạn. Cách sửa: tạo mật khẩu mới",
            "Lỗi do mật khẩu hết hạn: đổi secret trong GitHub rồi chạy lại.",
            "Sai mật khẩu database: sửa biến môi trường DB_HOST cho đúng.",
            "Màn hình đổi mật khẩu: thêm data-testid cho nút Lưu.",
            "Fix in `TokenService`: increase the clock skew to 60 seconds.",
            "**Secrets**: add JAVA_HOME in the repository settings.",
            "Call use_hf_hub_download_with_retry before the build.",
            "Run my_task_sk_partition_migration once."})
    void keepsTextsWithoutASecret(String text) {
        assertThat(CiResolutionText.clean(text)).isEqualTo(text);
    }

    @Test
    void staysFastOnHostileInput() {
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            for (String part : List.of("a.", "password", "**password", "`", "*_", "Mật khẩu ", "Mật khẩu a b c ", "password=`",
                    "hooks.slack.com", "discord.com/api/", "cookie*", "ghp_", "eyJaaaaaaaa.")) {
                try {
                    CiResolutionText.clean(part.repeat(8_000 / part.length()));
                } catch (GitCiReadException ignored) {
                    // Too long or empty after cleaning. Only the time counts.
                }
            }
        });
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
