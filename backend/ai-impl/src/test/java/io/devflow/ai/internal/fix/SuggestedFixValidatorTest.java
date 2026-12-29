package io.devflow.ai.internal.fix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.SuggestedFix;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * T-060 D3: the remediation answer is normalized and checked against the caps before anything reaches a client.
 * Every violation rejects the whole answer; nothing is truncated, and a rejection message names the rule only, so it
 * is safe to log next to untrusted model output.
 */
@DisplayName("SuggestedFixValidator: normalize, reject-not-truncate, control-character sanitization")
class SuggestedFixValidatorTest {

    static SuggestedFixDraft draft(String summary, List<String> steps, String diff, String confidence,
            List<String> caveats) {
        return new SuggestedFixDraft(summary, steps, diff, confidence, caveats);
    }

    static SuggestedFixDraft valid() {
        return draft("OrderTest timed out after 30s",
                List.of("Raise the timeout", "Re-run the suite"),
                "--- a/OrderTest.java\n+++ b/OrderTest.java\n@@ -1 +1 @@\n-\tassertFast();\n+\tassertFast(30);",
                "MEDIUM",
                List.of("Assumes the fixture is unchanged"));
    }

    @Test
    @DisplayName("a well-formed answer is accepted and normalized")
    void validAnswerIsNormalized() {
        SuggestedFixDraft normalized = SuggestedFixValidator.normalize(valid());

        assertThat(normalized.summary()).isEqualTo("OrderTest timed out after 30s");
        assertThat(normalized.steps()).containsExactly("Raise the timeout", "Re-run the suite");
        assertThat(normalized.confidence()).isEqualTo("MEDIUM");
        assertThat(normalized.caveats()).containsExactly("Assumes the fixture is unchanged");
    }

    // ------------------------------------------------------------------ summary

    @Test
    @DisplayName("a summary over the 600-character cap is rejected, never truncated")
    void overCapSummaryIsRejected() {
        String overCap = "s".repeat(SuggestedFix.MAX_SUMMARY_LENGTH + 1);

        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft(overCap, List.of("step"), null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("summary")
                .hasMessageNotContaining(overCap);
    }

    @Test
    @DisplayName("a summary exactly at the cap is accepted")
    void summaryAtTheCapIsAccepted() {
        String atCap = "s".repeat(SuggestedFix.MAX_SUMMARY_LENGTH);

        assertThat(SuggestedFixValidator.normalize(draft(atCap, List.of("step"), null, "LOW", null)).summary())
                .hasSize(SuggestedFix.MAX_SUMMARY_LENGTH);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\u0000\u0001"})
    @DisplayName("a missing, blank or control-only summary is rejected")
    void blankSummaryIsRejected(String summary) {
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft(summary, List.of("step"), null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("summary");
    }

    // ------------------------------------------------------------------ steps

    @Test
    @DisplayName("0 or more than 8 steps are rejected")
    void stepCountIsBounded() {
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", List.of(), null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("steps");
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", null, null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("steps");

        List<String> nine = new ArrayList<>();
        for (int i = 0; i < SuggestedFix.MAX_STEPS + 1; i++) {
            nine.add("step " + i);
        }
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", nine, null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("steps");

        assertThat(SuggestedFixValidator.normalize(draft("cause", nine.subList(0, SuggestedFix.MAX_STEPS), null,
                "LOW", null)).steps()).hasSize(SuggestedFix.MAX_STEPS);
    }

    @Test
    @DisplayName("a step over 300 characters is rejected, one at 300 is accepted, and blank steps are rejected")
    void stepLengthIsBounded() {
        String overCap = "x".repeat(SuggestedFix.MAX_STEP_LENGTH + 1);
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", List.of(overCap), null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("steps")
                .hasMessageNotContaining(overCap);

        String atCap = "x".repeat(SuggestedFix.MAX_STEP_LENGTH);
        assertThat(SuggestedFixValidator.normalize(draft("cause", List.of(atCap), null, "LOW", null)).steps())
                .containsExactly(atCap);

        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", List.of("  "), null, "LOW", null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("steps");
    }

    // ------------------------------------------------------------------ diff

    @Test
    @DisplayName("a diff over 20,000 characters is rejected, one at the cap is accepted, and null stays null")
    void diffLengthIsBounded() {
        String overCap = "d".repeat(SuggestedFix.MAX_DIFF_LENGTH + 1);
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", List.of("step"), overCap, "LOW",
                null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("diff");

        String atCap = "d".repeat(SuggestedFix.MAX_DIFF_LENGTH);
        assertThat(SuggestedFixValidator.normalize(draft("cause", List.of("step"), atCap, "LOW", null)).diff())
                .hasSize(SuggestedFix.MAX_DIFF_LENGTH);

        assertThat(SuggestedFixValidator.normalize(draft("cause", List.of("step"), null, "LOW", null)).diff())
                .isNull();
    }

    // ------------------------------------------------------------------ caveats

    @Test
    @DisplayName("more than 5 caveats, or a caveat over 200 characters, is rejected; none is allowed")
    void caveatsAreBounded() {
        List<String> six = List.of("1", "2", "3", "4", "5", "6");
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", List.of("step"), null, "LOW", six)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("caveats");

        String overCap = "c".repeat(SuggestedFix.MAX_CAVEAT_LENGTH + 1);
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(
                draft("cause", List.of("step"), null, "LOW", List.of(overCap))))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("caveats")
                .hasMessageNotContaining(overCap);

        assertThat(SuggestedFixValidator.normalize(
                draft("cause", List.of("step"), null, "LOW", six.subList(0, SuggestedFix.MAX_CAVEATS))).caveats())
                .hasSize(SuggestedFix.MAX_CAVEATS);
        assertThat(SuggestedFixValidator.normalize(draft("cause", List.of("step"), null, "LOW", null)).caveats())
                .isEmpty();
    }

    // ------------------------------------------------------------------ confidence

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"CERTAIN", "very high", "0.9", "HIGHEST"})
    @DisplayName("an unknown confidence is rejected")
    void invalidConfidenceIsRejected(String confidence) {
        assertThatThrownBy(() -> SuggestedFixValidator.normalize(draft("cause", List.of("step"), null, confidence,
                null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("confidence");
    }

    @ParameterizedTest
    @ValueSource(strings = {"low", "Medium", "HIGH", " high "})
    @DisplayName("a known confidence is normalized to the enum name")
    void confidenceIsNormalized(String confidence) {
        assertThat(SuggestedFixValidator.normalize(draft("cause", List.of("step"), null, confidence, null))
                .confidence()).isIn("LOW", "MEDIUM", "HIGH");
    }

    // ------------------------------------------------------------------ sanitization

    @Test
    @DisplayName("control characters are stripped from the summary while whitespace is collapsed")
    void summaryIsSanitized() {
        SuggestedFixDraft normalized = SuggestedFixValidator.normalize(
                draft("  Order\u0000Test\r\n  timed\tout  ", List.of("  step\u0007 one  "), null, "LOW", null));

        assertThat(normalized.summary()).isEqualTo("OrderTest timed out");
        assertThat(normalized.steps()).containsExactly("step one");
    }

    @Test
    @DisplayName("the diff keeps newlines and tabs but loses other control characters")
    void diffKeepsNewlinesAndTabs() {
        String diff = "--- a\n+++ b\n@@ -1,2 +1,2 @@\n-\told\u0000 line\r\n+\tnew line\n";

        String normalized = SuggestedFixValidator.normalize(
                draft("cause", List.of("step"), diff, "LOW", null)).diff();

        assertThat(normalized).contains("\n+\tnew line").contains("-\told line").doesNotContain("\u0000")
                .doesNotContain("\r");
    }

    @Test
    @DisplayName("a diff made only of control characters becomes null instead of an empty string")
    void controlOnlyDiffBecomesNull() {
        assertThat(SuggestedFixValidator.normalize(
                draft("cause", List.of("step"), "\u0000\r\u0001 ", "LOW", null)).diff()).isNull();
    }
}
