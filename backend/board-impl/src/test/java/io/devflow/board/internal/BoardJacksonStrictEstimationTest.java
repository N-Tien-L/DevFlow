package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardBulkActionRequest;
import io.devflow.board.api.BoardBulkActionType;
import io.devflow.board.api.BoardFilterCriteria;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateBoardFilterPresetRequest;
import io.devflow.board.api.CreateColumnRequest;
import io.devflow.board.api.CreateTaskLinkRequest;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.FilterDueOption;
import io.devflow.board.api.FilterPresetScope;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskLinkDirection;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.UpdateTaskRequest;
import io.devflow.board.internal.dto.PatchColumnRequest;
import io.devflow.board.internal.dto.PatchTaskEstimationRequest;
import io.devflow.board.internal.dto.PatchTaskScheduleRequest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Unit tests for strict JSON token validation registered in {@link BoardJacksonConfiguration}. */
class BoardJacksonStrictEstimationTest {

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        mapper.registerModule(new BoardJacksonConfiguration().boardStrictEstimationJacksonModule());
    }

    @Test
    void acceptsValidIntegralStoryPointsNullAndStringEnums() throws Exception {
        CreateTaskRequest created = mapper.readValue(
                "{\"title\":\"Task\",\"issueType\":\"BUG\",\"storyPoints\":5}",
                CreateTaskRequest.class);
        assertThat(created.getIssueType()).isEqualTo(TaskIssueType.BUG);
        assertThat(created.getStoryPoints()).isEqualTo(5);
        assertThat(created.isIssueTypeProvided()).isTrue();
        assertThat(created.isStoryPointsProvided()).isTrue();

        UpdateTaskRequest cleared = mapper.readValue(
                "{\"title\":\"Task\",\"priority\":\"HIGH\",\"storyPoints\":null}",
                UpdateTaskRequest.class);
        assertThat(cleared.hasStoryPoints()).isTrue();
        assertThat(cleared.storyPoints()).isNull();
        assertThat(cleared.hasIssueType()).isFalse();

        PatchTaskEstimationRequest patch = mapper.readValue(
                "{\"issueType\":\"FEATURE\",\"storyPoints\":8}",
                PatchTaskEstimationRequest.class);
        assertThat(patch.issueType()).isEqualTo(TaskIssueType.FEATURE);
        assertThat(patch.storyPoints()).isEqualTo(8);
        assertThat(patch.isInvalidStoryPoints()).isFalse();

        UUID targetId = UUID.randomUUID();
        CreateTaskLinkRequest link = mapper.readValue(
                "{\"direction\":\"BLOCKS\",\"targetTaskId\":\"" + targetId + "\"}",
                CreateTaskLinkRequest.class);
        assertThat(link.direction()).isEqualTo(TaskLinkDirection.BLOCKS);
    }

    @Test
    void rejectsNonIntegerStoryPointsOnCreateAndUpdateWithInvalidStoryPointsCause() {
        for (String badJson : new String[]{
                "{\"title\":\"T\",\"storyPoints\":3.5}",
                "{\"title\":\"T\",\"storyPoints\":5.0}",
                "{\"title\":\"T\",\"storyPoints\":\"5\"}",
                "{\"title\":\"T\",\"storyPoints\":true}",
                "{\"title\":\"T\",\"storyPoints\":[5]}",
                "{\"title\":\"T\",\"storyPoints\":99999999999999999999}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badJson, CreateTaskRequest.class))
                    .isInstanceOf(JsonMappingException.class)
                    .hasRootCauseInstanceOf(BoardApiException.class)
                    .satisfies(error -> {
                        BoardApiException root = (BoardApiException) error.getCause();
                        assertThat(root.code()).isEqualTo("INVALID_STORY_POINTS");
                    });

            assertThatThrownBy(() -> mapper.readValue(badJson, UpdateTaskRequest.class))
                    .isInstanceOf(JsonMappingException.class)
                    .hasRootCauseInstanceOf(BoardApiException.class)
                    .satisfies(error -> {
                        BoardApiException root = (BoardApiException) error.getCause();
                        assertThat(root.code()).isEqualTo("INVALID_STORY_POINTS");
                    });
        }
    }

    @Test
    void rejectsNumericEnumOrdinalsAcrossCreateUpdatePatchAndLinkRequests() {
        assertThatThrownBy(() -> mapper.readValue(
                "{\"title\":\"T\",\"issueType\":1}", CreateTaskRequest.class))
                .isInstanceOf(JsonMappingException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"title\":\"T\",\"priority\":\"HIGH\",\"issueType\":1}", UpdateTaskRequest.class))
                .isInstanceOf(JsonMappingException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"issueType\":1}", PatchTaskEstimationRequest.class))
                .isInstanceOf(JsonMappingException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"direction\":0,\"targetTaskId\":\"" + UUID.randomUUID() + "\"}", CreateTaskLinkRequest.class))
                .isInstanceOf(JsonMappingException.class);
    }

    @Test
    void acceptsValidFilterPresetAndBulkActionRequestsAndRejectsCoercionsOrUnknownFields() throws Exception {
        UUID labelId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID colId = UUID.randomUUID();

        CreateBoardFilterPresetRequest preset = mapper.readValue(
                "{\"name\":\"Urgent Bugs\",\"scope\":\"BOARD\",\"criteria\":{\"text\":\"auth\","
                        + "\"assigneeId\":\"unassigned\",\"priority\":\"URGENT\",\"labelIds\":[\"" + labelId + "\"],"
                        + "\"due\":\"OVERDUE\",\"issueType\":\"BUG\",\"blockedOnly\":true}}",
                CreateBoardFilterPresetRequest.class);
        assertThat(preset.scope()).isEqualTo(FilterPresetScope.BOARD);
        assertThat(preset.criteria().priority()).isEqualTo(TaskPriority.URGENT);
        assertThat(preset.criteria().due()).isEqualTo(FilterDueOption.OVERDUE);
        assertThat(preset.criteria().issueType()).isEqualTo(TaskIssueType.BUG);
        assertThat(preset.criteria().blockedOnly()).isTrue();
        assertThat(preset.criteria().labelIds()).containsExactly(labelId);

        BoardBulkActionRequest bulk = mapper.readValue(
                "{\"action\":\"MOVE\",\"taskIds\":[\"" + taskId + "\"],\"destinationColumnId\":\"" + colId + "\"}",
                BoardBulkActionRequest.class);
        assertThat(bulk.action()).isEqualTo(BoardBulkActionType.MOVE);
        assertThat(bulk.taskIds()).containsExactly(taskId);
        assertThat(bulk.destinationColumnId()).isEqualTo(colId);

        for (String badCriteria : new String[]{
                "{\"unknownField\":\"x\"}",
                "{\"text\":123}",
                "{\"blockedOnly\":\"true\"}",
                "{\"priority\":0}",
                "{\"due\":1}",
                "{\"labelIds\":[\"not-a-uuid\"]}",
                "{\"labelIds\":[null]}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badCriteria, BoardFilterCriteria.class))
                    .isInstanceOf(BoardApiException.class)
                    .satisfies(error -> assertThat(((BoardApiException) error).code()).isEqualTo("INVALID_FILTER_CRITERIA"));
        }

        for (String badPreset : new String[]{
                "{\"name\":\"A\",\"scope\":0,\"criteria\":{}}",
                "{\"name\":123,\"scope\":\"USER\",\"criteria\":{}}",
                "{\"name\":\"A\",\"scope\":\"USER\",\"criteria\":{},\"extra\":1}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badPreset, CreateBoardFilterPresetRequest.class))
                    .isInstanceOf(BoardApiException.class);
        }

        for (String badBulk : new String[]{
                "{\"action\":0,\"taskIds\":[\"" + taskId + "\"]}",
                "{\"action\":\"ARCHIVE\",\"taskIds\":[\"" + taskId + "\"],\"archived\":\"true\"}",
                "{\"action\":\"PRIORITY\",\"taskIds\":[\"" + taskId + "\"],\"priority\":2}",
                "{\"action\":\"ARCHIVE\",\"taskIds\":[null]}",
                "{\"action\":\"ARCHIVE\",\"taskIds\":[\"" + taskId + "\"],\"extra\":true}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badBulk, BoardBulkActionRequest.class))
                    .isInstanceOf(BoardApiException.class);
        }
    }

    @Test
    void acceptsValidWipLimitAndScheduleInstantsAndRejectsCoercions() throws Exception {
        CreateColumnRequest createdWithWip = mapper.readValue(
                "{\"name\":\"In Progress\",\"statusCategory\":\"IN_PROGRESS\",\"wipLimit\":3}",
                CreateColumnRequest.class);
        assertThat(createdWithWip.statusCategory()).isEqualTo(ColumnStatusCategory.IN_PROGRESS);
        assertThat(createdWithWip.wipLimit()).isEqualTo(3);

        CreateColumnRequest createdWithoutWip = mapper.readValue(
                "{\"name\":\"To Do\",\"statusCategory\":\"TODO\"}",
                CreateColumnRequest.class);
        assertThat(createdWithoutWip.wipLimit()).isNull();

        PatchColumnRequest clearWip = mapper.readValue("{\"wipLimit\":null}", PatchColumnRequest.class);
        assertThat(clearWip.isWipLimitPresent()).isTrue();
        assertThat(clearWip.wipLimit()).isNull();

        PatchColumnRequest omitWip = mapper.readValue("{\"name\":\"Renamed\"}", PatchColumnRequest.class);
        assertThat(omitWip.isWipLimitPresent()).isFalse();

        for (String badWip : new String[]{
                "{\"name\":\"C\",\"statusCategory\":\"TODO\",\"wipLimit\":2.5}",
                "{\"name\":\"C\",\"statusCategory\":\"TODO\",\"wipLimit\":2.0}",
                "{\"name\":\"C\",\"statusCategory\":\"TODO\",\"wipLimit\":\"3\"}",
                "{\"name\":\"C\",\"statusCategory\":\"TODO\",\"wipLimit\":true}",
                "{\"name\":\"C\",\"statusCategory\":\"TODO\",\"wipLimit\":[3]}",
                "{\"name\":\"C\",\"statusCategory\":\"TODO\",\"wipLimit\":99999999999999999999}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badWip, CreateColumnRequest.class))
                    .isInstanceOf(JsonMappingException.class)
                    .hasRootCauseInstanceOf(BoardApiException.class)
                    .satisfies(error -> assertThat(((BoardApiException) error.getCause()).code())
                            .isEqualTo("INVALID_WIP_LIMIT"));
        }

        for (String badPatchWip : new String[]{
                "{\"wipLimit\":2.5}",
                "{\"wipLimit\":\"3\"}",
                "{\"wipLimit\":false}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badPatchWip, PatchColumnRequest.class))
                    .isInstanceOf(JsonMappingException.class)
                    .hasRootCauseInstanceOf(BoardApiException.class)
                    .satisfies(error -> assertThat(((BoardApiException) error.getCause()).code())
                            .isEqualTo("INVALID_WIP_LIMIT"));
        }

        // Numeric statusCategory ordinal rejected.
        assertThatThrownBy(() -> mapper.readValue(
                "{\"name\":\"C\",\"statusCategory\":0}", CreateColumnRequest.class))
                .isInstanceOf(JsonMappingException.class);

        // Schedule instants accept ISO-8601 Z and offset timestamps and explicit nulls.
        PatchTaskScheduleRequest schedule = mapper.readValue(
                "{\"startDate\":\"2026-12-10T09:00:00+07:00\",\"dueDate\":\"2026-12-15T10:00:00Z\"}",
                PatchTaskScheduleRequest.class);
        assertThat(schedule.isStartDatePresent()).isTrue();
        assertThat(schedule.isDueDatePresent()).isTrue();
        assertThat(schedule.startDate()).isEqualTo(Instant.parse("2026-12-10T02:00:00Z"));
        assertThat(schedule.dueDate()).isEqualTo(Instant.parse("2026-12-15T10:00:00Z"));

        PatchTaskScheduleRequest clearStartOnly = mapper.readValue(
                "{\"startDate\":null}", PatchTaskScheduleRequest.class);
        assertThat(clearStartOnly.isStartDatePresent()).isTrue();
        assertThat(clearStartOnly.startDate()).isNull();
        assertThat(clearStartOnly.isDueDatePresent()).isFalse();

        // Reject epoch numbers, floats, booleans, bare dates, and impossible calendar dates.
        for (String badDate : new String[]{
                "{\"startDate\":1700000000}",
                "{\"startDate\":1700000000.5}",
                "{\"dueDate\":true}",
                "{\"startDate\":\"2026-12-10\"}",
                "{\"dueDate\":\"2026-02-30T10:00:00Z\"}",
                "{\"startDate\":\"not-a-date\"}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badDate, PatchTaskScheduleRequest.class))
                    .isInstanceOf(JsonMappingException.class);
        }

        assertThatThrownBy(() -> mapper.readValue(
                "{\"title\":\"T\",\"startDate\":1700000000}", CreateTaskRequest.class))
                .isInstanceOf(JsonMappingException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"title\":\"T\",\"priority\":\"MEDIUM\",\"dueDate\":1700000000}", UpdateTaskRequest.class))
                .isInstanceOf(JsonMappingException.class);
    }
}
