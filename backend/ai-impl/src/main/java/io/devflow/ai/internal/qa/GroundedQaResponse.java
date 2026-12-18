package io.devflow.ai.internal.qa;

import java.util.List;

/**
 * Structured grounded project Q&amp;A response (T-082). Declaration order is significant:
 * {@code reasoning_scratchpad} strictly precedes {@code missing_element} and {@code answerable}
 * (think-then-gap ordering). No {@code @Nullable} annotations are declared so
 * {@code StructuredOutputSchemaBuilder} produces {@code strict: true} with all six keys required;
 * boxed {@link Boolean} allows rejecting {@code null} on legacy non-native JSON responses.
 */
record GroundedQaResponse(
        List<String> citedTaskIds,
        String evidence_quote,
        String reasoning_scratchpad,
        String missing_element,
        Boolean answerable,
        String final_answer) {
}
