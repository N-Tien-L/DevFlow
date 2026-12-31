package io.devflow.ai.internal.assistant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.llm.DeterministicResponder;
import java.util.Optional;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** Offline answers of the assistant: fixed, generic and valid, never a claim about the task. */
@Component
class DeterministicAssistantResponder implements DeterministicResponder {

    static final String TEXT = "Offline mode: no AI provider is configured, so this is a fixed placeholder about "
            + "the task, not an analysis of it.";

    static final AssistantFixDraft FIX = new AssistantFixDraft("Unknown error (offline mode)",
            "The cause could not be named in offline mode.",
            "Replace this text with what was done to solve the failure.", null);

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public Optional<String> respond(Prompt prompt) {
        SystemMessage system = prompt.getSystemMessage();
        if (system == null || system.getText() == null || !system.getText().startsWith(AssistantPrompts.ROLE_LINE)) {
            return Optional.empty();
        }
        if (!system.getText().contains(AssistantPrompts.KIND + "FIX")) {
            return Optional.of(TEXT);
        }
        try {
            return Optional.of(JSON.writeValueAsString(FIX));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
