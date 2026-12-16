package io.devflow.ai.internal.fix;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.llm.DeterministicResponder;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/**
 * Offline answer for AI checklists: a fixed, generic four-step checklist in the structured-output JSON shape, so
 * {@code AI_PROVIDER=deterministic} yields a proposal that passes {@link AiChecklistValidator}.
 */
@Component
class DeterministicAiChecklistResponder implements DeterministicResponder {

    static final AiChecklistDraft PROPOSAL = new AiChecklistDraft(List.of(
            "Reproduce the reported behaviour in a failing test",
            "Implement the smallest change that satisfies the task",
            "Add or update automated tests for the change",
            "Open a pull request and verify the CI pipeline passes"));

    private final String json;

    DeterministicAiChecklistResponder() {
        try {
            this.json = new ObjectMapper().writeValueAsString(PROPOSAL);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public Optional<String> respond(Prompt prompt) {
        SystemMessage system = prompt.getSystemMessage();
        boolean checklist = system != null && system.getText() != null
                && system.getText().startsWith(AiChecklistPrompts.ROLE_LINE);
        return checklist ? Optional.of(json) : Optional.empty();
    }
}
