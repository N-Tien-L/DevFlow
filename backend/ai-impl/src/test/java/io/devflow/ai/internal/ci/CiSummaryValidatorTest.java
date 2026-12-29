package io.devflow.ai.internal.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.llm.AiMalformedOutputException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("CiSummaryValidator Unit Tests")
class CiSummaryValidatorTest {

    private final CiSummaryValidator validator = new CiSummaryValidator(100);

    @Test
    void acceptsValid3BulletSummaryUnderWordLimit() {
        String answer = """
                - Build failed due to missing dependency in build.gradle.
                - Error occurred during compilation of auth-impl module.
                - Add the required dependency and re-run gradle check.
                """;

        String validated = validator.validate(answer);

        assertThat(validated.lines().count()).isEqualTo(3);
        assertThat(validated).startsWith("- Build failed due to");
    }

    @Test
    void normalizesAsteriskBulletsToDashBullets() {
        String answer = """
                * Build failed due to missing dependency in build.gradle.
                * Error occurred during compilation of auth-impl module.
                * Add the required dependency and re-run gradle check.
                """;

        String validated = validator.validate(answer);

        assertThat(validated).isEqualTo("""
                - Build failed due to missing dependency in build.gradle.
                - Error occurred during compilation of auth-impl module.
                - Add the required dependency and re-run gradle check.
                """.strip());
    }

    @Test
    void rejectsBlankAnswer() {
        assertThatThrownBy(() -> validator.validate("   \n  "))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("blank");
    }

    @Test
    void rejectsOutputWithTwoBullets() {
        String answer = """
                - Root cause: syntax error in main.go
                - Failed step: go test ./...
                """;

        assertThatThrownBy(() -> validator.validate(answer))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("exactly 3 bullet points, found 2");
    }

    @Test
    void rejectsOutputWithFourBullets() {
        String answer = """
                - Root cause: syntax error in main.go
                - Failed step: go test ./...
                - File: main.go line 42
                - Suggested fix: remove extra parenthesis
                """;

        assertThatThrownBy(() -> validator.validate(answer))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("exactly 3 bullet points, found 4");
    }

    @Test
    void rejectsOutputExceedingWordLimit() {
        StringBuilder longBullet = new StringBuilder("- Root cause: ");
        for (int i = 0; i < 110; i++) {
            longBullet.append("word").append(i).append(" ");
        }
        String answer = longBullet + "\n- Step: build\n- Fix: retry";

        assertThatThrownBy(() -> validator.validate(answer))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("exceeds word limit");
    }

    @Test
    void acceptsExactly100ContentWordsExcludingBulletMarkers() {
        String b1 = "- " + repeatWords("alpha", 34);
        String b2 = "* " + repeatWords("beta", 33);
        String b3 = "- " + repeatWords("gamma", 33);
        String answer = b1 + "\n" + b2 + "\n" + b3;

        // 103 whitespace-delimited tokens including markers, 100 content words
        assertThat(CiSummaryValidator.countWords(answer)).isEqualTo(100);
        String validated = validator.validate(answer);
        assertThat(validated.lines().toList()).hasSize(3).allMatch(line -> line.startsWith("- "));
    }

    @Test
    void rejects101ContentWordsExcludingBulletMarkers() {
        String answer = "- " + repeatWords("alpha", 34) + "\n"
                + "- " + repeatWords("beta", 34) + "\n"
                + "- " + repeatWords("gamma", 33);

        assertThat(CiSummaryValidator.countWords(answer)).isEqualTo(101);
        assertThatThrownBy(() -> validator.validate(answer))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("word_limit_exceeded")
                .hasMessageContaining("101")
                .hasMessageNotContaining("alpha");
    }

    @Test
    void rejectsEmptyBulletBodies() {
        assertThatThrownBy(() -> validator.validate("- First line.\n-   \n- Third line."))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("empty_bullet");

        assertThatThrownBy(() -> validator.validate("- First line.\n* \n- Third line."))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("empty_bullet");

        assertThatThrownBy(() -> validator.validate("- First.\n-   \n- Second.\n- Third."))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("empty_bullet");

        assertThatThrownBy(() -> validator.validate("- A\n-\n- B\n- C"))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("empty_bullet");

        assertThatThrownBy(() -> validator.validate("- A\n*\n- C"))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("empty_bullet");
    }

    @Test
    void validateWithDetailsReturnsActionableCodesWithoutLeakingContent() {
        var blank = validator.validateWithDetails(null);
        assertThat(blank.valid()).isFalse();
        assertThat(blank.errors()).anyMatch(err -> err.startsWith("empty_output:"));

        var mismatch = validator.validateWithDetails("- SecretCanaryTokenOnlyOne");
        assertThat(mismatch.valid()).isFalse();
        assertThat(mismatch.errors()).anyMatch(err -> err.startsWith("bullet_count_mismatch:"));
        assertThat(mismatch.errors()).noneMatch(err -> err.contains("SecretCanaryTokenOnlyOne"));
    }

    private static String repeatWords(String prefix, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(prefix).append(i);
        }
        return sb.toString();
    }
}
