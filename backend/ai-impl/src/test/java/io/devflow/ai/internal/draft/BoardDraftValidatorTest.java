package io.devflow.ai.internal.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.BoardDraftColumnCategory;
import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.internal.config.AiProperties;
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

    @Test
    @DisplayName("priority and checklist are optional and normalized within plan limits")
    void normalizesOptionalPriorityAndChecklist() {
        List<RawColumn> twoCols = List.of(new RawColumn("Todo", "TODO"), new RawColumn("Done", "DONE"));
        BoardDraftLlmOutput missingFields = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols,
                List.of(new RawTask(0, "Task 1", null, null, null)));
        BoardDraftLlmOutput normalizedMissing = BoardDraftValidator.normalize(missingFields);
        assertThat(normalizedMissing.tasks().get(0).priority()).isNull();
        assertThat(normalizedMissing.tasks().get(0).checklist()).isEmpty();

        List<String> fiveItems = List.of(" one ", "two", "three", "four", "x".repeat(200));
        BoardDraftLlmOutput rich = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols,
                List.of(
                        new RawTask(0, "Task 1", null, " high ", fiveItems),
                        new RawTask(0, "Task 2", null, "CRITICAL", List.of("ok", "   ", "<script></script>"))));
        BoardDraftLlmOutput normalized = BoardDraftValidator.normalize(rich);

        assertThat(normalized.tasks().get(0).priority()).isEqualTo("HIGH");
        assertThat(normalized.tasks().get(0).checklist())
                .containsExactly("one", "two", "three", "four", "x".repeat(200));
        assertThat(normalized.tasks().get(1).priority()).isNull();
        assertThat(normalized.tasks().get(1).checklist()).containsExactly("ok");

        BoardDraftProposal proposal = BoardDraftValidator.toProposal(UUID.randomUUID(), normalized);
        assertThat(proposal.tasks().get(0).priority()).isEqualTo("HIGH");
        assertThat(proposal.tasks().get(0).checklist())
                .containsExactly("one", "two", "three", "four", "x".repeat(200));
        assertThat(proposal.tasks().get(1).priority()).isNull();
        assertThat(proposal.tasks().get(1).checklist()).containsExactly("ok");
    }

    @Test
    @DisplayName("more than five checklist items or an item over 200 characters is refused with a fixed rule")
    void rejectsChecklistBeyondPlanLimits() {
        List<RawColumn> twoCols = List.of(new RawColumn("Todo", "TODO"), new RawColumn("Done", "DONE"));
        BoardDraftLlmOutput tooMany = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols,
                List.of(new RawTask(0, "Task", null, null, List.of("1", "2", "3", "4", "5", "6"))));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(tooMany))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage("checklist: at most 5");

        BoardDraftLlmOutput tooLong = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", twoCols,
                List.of(new RawTask(0, "Task", null, null, List.of("x".repeat(201)))));
        assertThatThrownBy(() -> BoardDraftValidator.normalize(tooLong))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage("checklist: at most 200 characters");
    }

    @Test
    @DisplayName("starter tasks in a DONE column move to the first TODO column")
    void movesDoneColumnTasksToFirstTodoColumn() {
        List<RawColumn> columns = List.of(
                new RawColumn("Doing", "IN_PROGRESS"),
                new RawColumn("Backlog", "TODO"),
                new RawColumn("Done", "DONE"));
        BoardDraftLlmOutput draft = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", columns,
                List.of(
                        new RawTask(2, "Task in done", "Desc", "HIGH", List.of("step")),
                        new RawTask(0, "Task in progress", null)));

        BoardDraftProposal proposal = BoardDraftValidator.toProposal(
                UUID.randomUUID(), BoardDraftValidator.normalize(draft));

        assertThat(proposal.tasks().get(0).columnIndex()).isEqualTo(1);
        assertThat(proposal.tasks().get(0).priority()).isEqualTo("HIGH");
        assertThat(proposal.tasks().get(0).checklist()).containsExactly("step");
        assertThat(proposal.tasks().get(1).columnIndex()).isEqualTo(0);
    }

    @Test
    @DisplayName("without a TODO column a done-column task moves to the first column that is not DONE")
    void movesDoneColumnTasksToFirstNonDoneColumn() {
        List<RawColumn> columns = List.of(
                new RawColumn("Doing", "IN_PROGRESS"),
                new RawColumn("Review", "IN_REVIEW"),
                new RawColumn("Done", "DONE"));
        BoardDraftLlmOutput draft = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", columns,
                List.of(
                        new RawTask(2, "Task in done", null),
                        new RawTask(1, "Task in review", null)));

        BoardDraftLlmOutput normalized = BoardDraftValidator.normalize(draft);

        assertThat(normalized.tasks().get(0).columnIndex()).isEqualTo(0);
        assertThat(normalized.tasks().get(1).columnIndex()).isEqualTo(1);
    }

    @Test
    @DisplayName("a draft of only DONE columns is refused with a fixed rule")
    void refusesDraftWithOnlyDoneColumns() {
        List<RawColumn> columns = List.of(new RawColumn("Done", "DONE"), new RawColumn("Finished", "DONE"));
        BoardDraftLlmOutput draft = new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board", columns,
                List.of(new RawTask(0, "Task in done", null)));

        assertThatThrownBy(() -> BoardDraftValidator.normalize(draft))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage("task in a done column without a work column");
    }

    @Test
    @DisplayName("largest draft of 12 tasks with five checklist items fits the output token limit")
    void largestDraftFitsOutputTokenBudget() throws Exception {
        List<RawColumn> columns = List.of(
                new RawColumn("Backlog", "TODO"),
                new RawColumn("Ready", "TODO"),
                new RawColumn("In Progress", "IN_PROGRESS"),
                new RawColumn("Review", "IN_REVIEW"),
                new RawColumn("QA", "IN_REVIEW"),
                new RawColumn("Done", "DONE"));
        List<RawTask> tasks = IntStream.range(0, 12)
                .mapToObj(i -> new RawTask(i % 6,
                        "Xây dựng phần việc số " + (i + 1) + " cho hệ thống quản lý đơn hàng",
                        "Triển khai chức năng cần thiết, kiểm tra dữ liệu đầu vào và viết kiểm thử tự động.",
                        i % 2 == 0 ? "HIGH" : "MEDIUM",
                        List.of("Tạo bảng cơ sở dữ liệu và migration",
                                "Viết hàm xử lý chính cho luồng công việc",
                                "Thêm kiểm tra dữ liệu đầu vào",
                                "Viết kiểm thử đơn vị cho phần mới",
                                "Cập nhật tài liệu và cấu hình triển khai")))
                .toList();
        BoardDraftLlmOutput draft = new BoardDraftLlmOutput(Boolean.TRUE, null,
                "Một hệ thống quản lý đơn hàng cho nhóm bán lẻ nội bộ.", "Order Management Board", columns, tasks);

        String json = new ObjectMapper().writeValueAsString(draft);
        int estimatedTokens = (json.length() + 3) / 4;
        int limit = new AiProperties().getBoardDraft().getMaxOutputTokens();

        assertThat(estimatedTokens).isLessThanOrEqualTo(limit);
        assertThat(BoardDraftPrompts.SYSTEM)
                .contains("priority")
                .contains("checklist")
                .contains("0 to 5")
                .contains("200");
    }
}
