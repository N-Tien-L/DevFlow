package io.devflow.ai.internal.draft;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawColumn;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawTask;
import io.devflow.ai.internal.llm.DeterministicResponder;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/**
 * Offline deterministic answer for board draft generation (T-073 D9): returns schema-valid JSON matching
 * {@link BoardDraftLlmOutput} that passes {@link BoardDraftValidator}.
 */
@Component
class DeterministicBoardDraftResponder implements DeterministicResponder {

    static final String UNPLANNABLE_MARKER = "__UNPLANNABLE__";

    static final BoardDraftLlmOutput DRAFT = new BoardDraftLlmOutput(
            Boolean.TRUE,
            null,
            "Starter Kanban board draft generated in offline mode from the project brief.",
            "Project Delivery Board",
            List.of(
                    new RawColumn("Backlog", "TODO"),
                    new RawColumn("In Progress", "IN_PROGRESS"),
                    new RawColumn("In Review", "IN_REVIEW"),
                    new RawColumn("Done", "DONE")),
            List.of(
                    new RawTask(0, "Define scope and milestones",
                            "Outline core deliverables and acceptance criteria for the first release.",
                            "HIGH", List.of("List core deliverables", "Agree acceptance criteria")),
                    new RawTask(0, "Set up repository and CI pipeline",
                            "Initialize project structure, linting, and automated test workflows.",
                            "MEDIUM", List.of("Create repository", "Run lint and tests in CI")),
                    new RawTask(1, "Implement core application workflow",
                            "Build the primary user-facing functionality with automated tests.",
                            "HIGH", List.of("Build the main flow", "Cover it with automated tests")),
                    new RawTask(2, "Review release readiness",
                            "Verify security checks, documentation, and deployment steps.",
                            "LOW", List.of("Check security and docs", "Confirm deployment steps"))));

    static final BoardDraftLlmOutput UNPLANNABLE_DRAFT = new BoardDraftLlmOutput(
            Boolean.FALSE,
            "The submitted text does not describe an actionable software project.",
            null,
            null,
            List.of(),
            List.of());

    private final String validJson;
    private final String unplannableJson;

    DeterministicBoardDraftResponder() {
        ObjectMapper mapper = new ObjectMapper();
        try {
            this.validJson = mapper.writeValueAsString(DRAFT);
            this.unplannableJson = mapper.writeValueAsString(UNPLANNABLE_DRAFT);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Override
    public Optional<String> respond(Prompt prompt) {
        SystemMessage system = prompt.getSystemMessage();
        boolean matches = system != null && system.getText() != null
                && system.getText().startsWith(BoardDraftPrompts.ROLE_LINE);
        if (!matches) {
            return Optional.empty();
        }
        boolean unplannable = prompt.getInstructions().stream()
                .filter(UserMessage.class::isInstance)
                .map(Message::getText)
                .anyMatch(text -> text != null && text.contains(UNPLANNABLE_MARKER));
        return Optional.of(unplannable ? unplannableJson : validJson);
    }
}
