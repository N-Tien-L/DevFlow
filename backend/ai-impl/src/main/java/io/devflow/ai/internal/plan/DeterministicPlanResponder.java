package io.devflow.ai.internal.plan;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.llm.DeterministicResponder;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** Offline answer: the same two general tasks for every request. */
@Component
class DeterministicPlanResponder implements DeterministicResponder {
    static final PlanOutput PLAN = new PlanOutput(List.of(), List.of(
            new PlanOutput.PlannedTask("Agree on scope and acceptance criteria",
                    "The team knows what has to work when this is done.", null,
                    List.of("List open questions", "Write the acceptance criteria")),
            new PlanOutput.PlannedTask("Build and test the change",
                    "The agreed behaviour works and has automated tests.", null,
                    List.of("Implement the behaviour", "Add automated tests", "Ask for a review"))));

    @Override
    public Optional<String> respond(Prompt prompt) {
        var system = prompt.getSystemMessage();
        if (system == null || system.getText() == null || !system.getText().startsWith(PlanPrompts.ROLE_LINE)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ObjectMapper().writeValueAsString(PLAN));
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
