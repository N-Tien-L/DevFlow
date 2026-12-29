package io.devflow.ai.internal.summary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.llm.DeterministicResponder;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/**
 * Offline deterministic answer for card summarization (T-073 D9): returns schema-valid JSON matching
 * {@link TaskSummaryLlmDraft} that passes {@link TaskSummaryValidator}.
 */
@Component
class DeterministicTaskSummaryResponder implements DeterministicResponder {

    static final TaskSummaryLlmDraft DRAFT = new TaskSummaryLlmDraft(
            "Summary of the task discussion and linked activity generated in offline mode.",
            List.of("Keep implementation aligned with the agreed task acceptance criteria."),
            List.of("Confirm whether additional edge cases need follow-up verification."),
            List.of("Review the latest updates and complete verification before closing the task."));

    private final String json;

    DeterministicTaskSummaryResponder() {
        try {
            this.json = new ObjectMapper().writeValueAsString(DRAFT);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public Optional<String> respond(Prompt prompt) {
        SystemMessage system = prompt.getSystemMessage();
        boolean matches = system != null && system.getText() != null
                && system.getText().startsWith(TaskSummaryPrompts.ROLE_LINE);
        return matches ? Optional.of(json) : Optional.empty();
    }
}
