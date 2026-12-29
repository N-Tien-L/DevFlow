package io.devflow.ai.internal.summary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TaskSummaryValidator: normalize, reject-not-truncate, bounded 4 sections")
class TaskSummaryValidatorTest {

    @Test
    @DisplayName("valid draft is normalized and missing null section lists are rejected for retry")
    void acceptsValidDraftAndNormalizes() {
        TaskSummaryLlmDraft draft = new TaskSummaryLlmDraft(
                "  <b>Team agreed</b>\r\n on retry backoff.  ",
                List.of("  Use 500ms initial backoff  "),
                List.of(),
                List.of());

        TaskSummaryLlmDraft normalized = TaskSummaryValidator.normalize(draft);

        assertThat(normalized.overview()).isEqualTo("Team agreed on retry backoff.");
        assertThat(normalized.decisions()).containsExactly("Use 500ms initial backoff");
        assertThat(normalized.openQuestions()).isEmpty();
        assertThat(normalized.nextActions()).isEmpty();

        assertThatThrownBy(() -> TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft("Overview", List.of(), null, List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("openQuestions");
    }

    @Test
    @DisplayName("rejects null draft or blank/over-cap overview without leaking text")
    void rejectsInvalidOverview() {
        assertThatThrownBy(() -> TaskSummaryValidator.normalize(null))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThatThrownBy(() -> TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft("   ", List.of(), List.of(), List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("overview");

        String tooLong = "x ".repeat(350); // 700 chars > 600
        assertThatThrownBy(() -> TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft(tooLong, List.of(), List.of(), List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("overview")
                .hasMessageNotContaining(tooLong);
    }

    @Test
    @DisplayName("rejects section with more than 6 items rather than truncating")
    void rejectsTooManySectionItems() {
        List<String> seven = List.of("1", "2", "3", "4", "5", "6", "7");

        assertThatThrownBy(() -> TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft("Overview", seven, List.of(), List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("decisions");
    }

    @Test
    @DisplayName("rejects blank or over-240-char section items")
    void rejectsBlankOrOverCapItem() {
        assertThatThrownBy(() -> TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft("Overview", List.of(), List.of("   "), List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("openQuestions");

        String overCap = "a ".repeat(130); // > 240 chars
        assertThatThrownBy(() -> TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft("Overview", List.of(), List.of(), List.of(overCap))))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("nextActions")
                .hasMessageNotContaining(overCap);

        String atCap = "w ".repeat(TaskSummaryProposal.MAX_ITEM_LENGTH / 2).strip();
        assertThat(TaskSummaryValidator.normalize(
                new TaskSummaryLlmDraft("Overview", List.of(), List.of(), List.of(atCap))).nextActions())
                .containsExactly(atCap);
    }
}
