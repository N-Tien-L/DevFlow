package io.devflow.ai.internal.fix;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * T-060 D2/D3: a checklist answer is normalized and checked against the board's own checklist rules (1-10 items of
 * 1-255 characters after trimming). Out-of-range answers are rejected, never truncated or silently dropped.
 */
@DisplayName("AiChecklistValidator: normalize, reject-not-truncate, 1-10 items of 1-255 chars")
class AiChecklistValidatorTest {

    private static AiChecklistDraft draft(List<String> items) {
        return new AiChecklistDraft(items);
    }

    @Test
    @DisplayName("1-10 non-blank items are accepted and trimmed")
    void validItemsAreAccepted() {
        assertThat(AiChecklistValidator.normalize(draft(List.of("  Run the tests  "))).items())
                .containsExactly("Run the tests");
        assertThat(AiChecklistValidator.normalize(draft(List.of("Run `npm ci` again"))).items())
                .containsExactly("Run npm ci again");
        assertThat(AiChecklistValidator.normalize(draft(tenItems())).items()).hasSize(AiChecklistProposal.MAX_ITEMS);
    }

    @Test
    @DisplayName("0 items is rejected")
    void zeroItemsIsRejected() {
        assertThatThrownBy(() -> AiChecklistValidator.normalize(draft(List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("items");
        assertThatThrownBy(() -> AiChecklistValidator.normalize(draft(null)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("items");
    }

    @Test
    @DisplayName("11 items is rejected, never truncated to 10")
    void elevenItemsIsRejected() {
        List<String> eleven = tenItems();
        eleven.add("eleven");

        assertThatThrownBy(() -> AiChecklistValidator.normalize(draft(eleven)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("items");
    }

    @Test
    @DisplayName("a 256-character item is rejected, a trimmed 255-character item is accepted")
    void itemLengthIsBoundedAfterTrimming() {
        String overCap = "x".repeat(AiChecklistProposal.MAX_ITEM_LENGTH + 1);
        assertThatThrownBy(() -> AiChecklistValidator.normalize(draft(List.of(overCap))))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("item")
                .hasMessageNotContaining(overCap);

        String atCapTrimmed = "   " + "y".repeat(AiChecklistProposal.MAX_ITEM_LENGTH) + "   ";
        assertThat(AiChecklistValidator.normalize(draft(List.of(atCapTrimmed))).items())
                .containsExactly("y".repeat(AiChecklistProposal.MAX_ITEM_LENGTH));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "\u0000\u0001"})
    @DisplayName("a blank or control-only item is rejected")
    void blankItemIsRejected(String item) {
        assertThatThrownBy(() -> AiChecklistValidator.normalize(draft(List.of(item))))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("item");
    }

    @Test
    @DisplayName("a null item is rejected")
    void nullItemIsRejected() {
        List<String> items = new ArrayList<>();
        items.add(null);

        assertThatThrownBy(() -> AiChecklistValidator.normalize(draft(items)))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("item");
    }

    @Test
    @DisplayName("control characters and newlines are stripped from an item")
    void itemsAreSanitized() {
        assertThat(AiChecklistValidator.normalize(draft(List.of("  Run\u0000 the\r\n tests  "))).items())
                .containsExactly("Run the tests");
    }

    private static List<String> tenItems() {
        List<String> items = new ArrayList<>();
        for (int i = 1; i <= AiChecklistProposal.MAX_ITEMS; i++) {
            items.add("item " + i);
        }
        return items;
    }
}
