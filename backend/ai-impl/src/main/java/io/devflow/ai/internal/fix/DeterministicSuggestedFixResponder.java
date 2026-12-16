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
 * Offline answer for suggested fixes: a fixed, generic remediation in the structured-output JSON shape, so
 * {@code AI_PROVIDER=deterministic} yields an answer that passes {@link SuggestedFixValidator}. It never claims a
 * specific cause of the user's failure.
 */
@Component
class DeterministicSuggestedFixResponder implements DeterministicResponder {

    static final SuggestedFixDraft FIX = new SuggestedFixDraft(
            "The failure could not be diagnosed automatically in offline mode.",
            List.of("Open the failing job and read the first error in its log",
                    "Reproduce the failure locally for the failing commit",
                    "Fix the cause and re-run the pipeline"),
            null,
            "LOW",
            List.of("Offline mode returns a generic remediation, not a diagnosis of this failure"));

    private final String json;

    DeterministicSuggestedFixResponder() {
        try {
            this.json = new ObjectMapper().writeValueAsString(FIX);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public Optional<String> respond(Prompt prompt) {
        SystemMessage system = prompt.getSystemMessage();
        boolean suggestedFix = system != null && system.getText() != null
                && system.getText().startsWith(SuggestedFixPrompts.ROLE_LINE);
        return suggestedFix ? Optional.of(json) : Optional.empty();
    }
}
