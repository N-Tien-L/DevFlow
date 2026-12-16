package io.devflow.ai.internal.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.BoardDraftColumnCategory;
import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawColumn;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawTask;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("BoardDraftValidator: plannable flag, 2..6 unique columns, 1..12 valid tasks")
class BoardDraftValidatorTest {

    @Test
    @DisplayName("valid 6-column / 12-task max-size draft normalizes and converts to BoardDraftProposal")
    void acceptsMaxSizeSixColumnsTwelveTasks() {
        List<RawColumn> columns = List.of(
                new RawColumn("Backlog", "todo"),
                new RawColumn("Ready", "TODO"),
                new RawColumn("In Progress", "IN_PROGRESS"),
                new RawColumn("Code Review", "IN_REVIEW"),
                new RawColumn("QA", "IN_REVIEW"),
                new RawColumn("Done", "DONE"));
        List<RawTask> tasks = IntStream.range(0, 12)
                .mapToObj(i -> new RawTask(i % 6, "Task " + (i + 1), "Details for task " + (i + 1)))
                .toList();

        BoardDraftLlmOutput normalized = BoardDraftValidator.normalize(new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Full product delivery scope", "Delivery Board", columns, tasks));
        UUID workspaceId = UUID.randomUUID();
        BoardDraftProposal proposal = BoardDraftValidator.toProposal(workspaceId, normalized);

        assertThat(proposal.workspaceId()).isEqualTo(workspaceId);
        assertThat(proposal.columns()).hasSize(6);
        assertThat(proposal.columns().get(0).statusCategory()).isEqualTo(BoardDraftColumnCategory.TODO);
        assertThat(proposal.tasks()).hasSize(12);
    }

    @Test
    @DisplayName("plannable=false passes validator with sanitized reason and empty lists")
    void acceptsUnplannableDecision() {
        BoardDraftLlmOutput normalized = BoardDraftValidator.normalize(new BoardDraftLlmOutput(
                Boolean.FALSE, "  <b>Just a greeting</b> with no project scope.  ", null, null, null, null));

        assertThat(normalized.plannable()).isFalse();
        assertThat(normalized.unplannableReason()).isEqualTo("Just a greeting with no project scope.");
        assertThat(normalized.columns()).isEmpty();
        assertThat(normalized.tasks()).isEmpty();
    }

    @Test
    @DisplayName("missing plannable flag is rejected as malformed")
    void rejectsMissingPlannableFlag() {
        assertThatThrownBy(() -> BoardDraftValidator.normalize(
                new BoardDraftLlmOutput(null, null, "Summary", "Board", List.of(), List.of())))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("plannable");
    }

    @Test
    @DisplayName("rejects duplicate case-insensitive trimmed column names")
    void rejectsDuplicateColumnNames() {
        BoardDraftLlmOutput draft = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board",
                List.of(new RawColumn("To Do", "TODO"), new RawColumn("  to do  ", "IN_PROGRESS")),
                List.of(new RawTask(0, "Task 1", null)));

        assertThatThrownBy(() -> BoardDraftValidator.normalize(draft))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("duplicate column");
    }

    @Test
    @DisplayName("rejects invalid column statusCategory, column count outside 2..6, and blank column name")
    void rejectsInvalidColumns() {
        BoardDraftLlmOutput badCategory = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board",
                List.of(new RawColumn("Backlog", "BLOCKED"), new RawColumn("Done", "DONE")),
                List.of(new RawTask(0, "Task 1", null)));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(badCategory))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("statusCategory");

        BoardDraftLlmOutput tooFewColumns = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board",
                List.of(new RawColumn("Only One", "TODO")),
                List.of(new RawTask(0, "Task 1", null)));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(tooFewColumns))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("columns count");

        List<RawColumn> sevenColumns = IntStream.range(0, 7)
                .mapToObj(i -> new RawColumn("Col " + i, "TODO")).toList();
        BoardDraftLlmOutput tooManyColumns = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", sevenColumns,
                List.of(new RawTask(0, "Task 1", null)));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(tooManyColumns))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("columns count");
    }

    @Test
    @DisplayName("rejects out-of-range columnIndex and task count outside 1..12")
    void rejectsInvalidTasks() {
        List<RawColumn> twoCols = List.of(new RawColumn("Todo", "TODO"), new RawColumn("Done", "DONE"));

        BoardDraftLlmOutput outOfRangeIndex = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols,
                List.of(new RawTask(2, "Task 1", null)));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(outOfRangeIndex))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("columnIndex");

        BoardDraftLlmOutput negativeIndex = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols,
                List.of(new RawTask(-1, "Task 1", null)));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(negativeIndex))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("columnIndex");

        BoardDraftLlmOutput zeroTasks = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols, List.of());
        assertThatThrownBy(() -> BoardDraftValidator.normalize(zeroTasks))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("tasks count");

        List<RawTask> thirteenTasks = IntStream.range(0, 13)
                .mapToObj(i -> new RawTask(0, "Task " + i, null)).toList();
        BoardDraftLlmOutput tooManyTasks = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols, thirteenTasks);
        assertThatThrownBy(() -> BoardDraftValidator.normalize(tooManyTasks))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageContaining("tasks count");
    }
}
