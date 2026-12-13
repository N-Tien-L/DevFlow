package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.AutomationActionType;
import io.devflow.board.api.AutomationTriggerType;
import io.devflow.board.api.CreateAutomationRuleRequest;
import io.devflow.board.api.CreateRecurringTaskRequest;
import io.devflow.board.api.CreateTaskFromTemplateRequest;
import io.devflow.board.api.CreateTaskTemplateRequest;
import io.devflow.board.api.RecurringCadence;
import io.devflow.board.internal.dto.PatchAutomationRuleRequest;
import io.devflow.board.internal.dto.PatchRecurringTaskRequest;
import io.devflow.board.internal.dto.PatchTaskTemplateRequest;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Unit tests for T-075 strict Jackson deserializers and deterministic recurring cadence advancement. */
class BoardAutomationJacksonAndCadenceTest {

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        mapper.registerModule(new BoardJacksonConfiguration().boardStrictEstimationJacksonModule());
    }

    @Test
    void acceptsValidRuleTemplateAndRecurringRequests() throws Exception {
        UUID colId = UUID.randomUUID();
        UUID tplId = UUID.randomUUID();

        CreateAutomationRuleRequest rule = mapper.readValue(
                "{\"name\":\"Auto High\",\"enabled\":true,\"triggerType\":\"TASK_MOVED_TO_CATEGORY\","
                        + "\"triggerConfig\":{\"statusCategory\":\"IN_REVIEW\"},"
                        + "\"actionType\":\"SET_PRIORITY\",\"actionConfig\":{\"priority\":\"HIGH\"}}",
                CreateAutomationRuleRequest.class);
        assertThat(rule.triggerType()).isEqualTo(AutomationTriggerType.TASK_MOVED_TO_CATEGORY);
        assertThat(rule.actionType()).isEqualTo(AutomationActionType.SET_PRIORITY);

        CreateTaskTemplateRequest tpl = mapper.readValue(
                "{\"name\":\"Hotfix\",\"defaultIssueType\":\"BUG\",\"defaultPriority\":\"URGENT\","
                        + "\"defaultStoryPoints\":3,\"checklistItems\":[\"Reproduce\",\"Deploy\"]}",
                CreateTaskTemplateRequest.class);
        assertThat(tpl.defaultStoryPoints()).isEqualTo(3);
        assertThat(tpl.checklistItems()).containsExactly("Reproduce", "Deploy");

        CreateTaskFromTemplateRequest fromTpl = mapper.readValue(
                "{\"templateId\":\"" + tplId + "\",\"title\":\"Fix login\",\"storyPoints\":null}",
                CreateTaskFromTemplateRequest.class);
        assertThat(fromTpl.getTemplateId()).isEqualTo(tplId);
        assertThat(fromTpl.isStoryPointsProvided()).isTrue();
        assertThat(fromTpl.getStoryPoints()).isNull();

        CreateRecurringTaskRequest rec = mapper.readValue(
                "{\"columnId\":\"" + colId + "\",\"title\":\"Weekly triage\",\"cadence\":\"WEEKLY\","
                        + "\"intervalValue\":2,\"dayOfWeek\":1,\"nextRunAt\":\"2026-12-21T09:00:00Z\"}",
                CreateRecurringTaskRequest.class);
        assertThat(rec.cadence()).isEqualTo(RecurringCadence.WEEKLY);
        assertThat(rec.intervalValue()).isEqualTo(2);
        assertThat(rec.dayOfWeek()).isEqualTo(1);
    }

    @Test
    void rejectsCoercionsEnumOrdinalsMalformedUuidsAndUnknownFields() {
        UUID colId = UUID.randomUUID();

        for (String badRule : new String[]{
                "{\"name\":\"R\",\"triggerType\":0,\"actionType\":\"SET_PRIORITY\"}",
                "{\"name\":\"R\",\"enabled\":\"true\",\"triggerType\":\"TASK_CREATED\",\"actionType\":\"SET_PRIORITY\"}",
                "{\"name\":\"R\",\"triggerType\":\"TASK_CREATED\",\"actionType\":\"SET_PRIORITY\",\"extra\":1}",
                "{\"name\":\"R\",\"triggerType\":\"TASK_MOVED_TO_COLUMN\",\"triggerConfig\":{\"columnId\":\"bad\"},\"actionType\":\"SET_PRIORITY\"}",
                "{\"name\":\"R\",\"triggerType\":\"TASK_CREATED\",\"actionType\":\"SET_PRIORITY\",\"actionConfig\":{\"priority\":1}}",
                "{\"name\":\"R\",\"triggerType\":\"TASK_CREATED\",\"actionType\":\"ADD_COMMENT\",\"actionConfig\":{\"unknown\":true}}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badRule, CreateAutomationRuleRequest.class))
                    .isInstanceOf(BoardApiException.class);
        }

        for (String badTemplate : new String[]{
                "{\"name\":\"T\",\"defaultStoryPoints\":3.5}",
                "{\"name\":\"T\",\"defaultStoryPoints\":\"3\"}",
                "{\"name\":\"T\",\"defaultIssueType\":1}",
                "{\"name\":\"T\",\"checklistItems\":[123]}",
                "{\"name\":\"T\",\"extra\":true}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badTemplate, CreateTaskTemplateRequest.class))
                    .isInstanceOf(BoardApiException.class);
        }

        for (String badRecurring : new String[]{
                "{\"columnId\":\"" + colId + "\",\"title\":\"R\",\"cadence\":0}",
                "{\"columnId\":\"" + colId + "\",\"title\":\"R\",\"cadence\":\"DAILY\",\"intervalValue\":1.5}",
                "{\"columnId\":\"" + colId + "\",\"title\":\"R\",\"cadence\":\"WEEKLY\",\"dayOfWeek\":\"1\"}",
                "{\"columnId\":\"" + colId + "\",\"title\":\"R\",\"cadence\":\"DAILY\",\"nextRunAt\":\"not-a-date\"}",
                "{\"columnId\":\"" + colId + "\",\"title\":\"R\",\"cadence\":\"DAILY\",\"extra\":1}"
        }) {
            assertThatThrownBy(() -> mapper.readValue(badRecurring, CreateRecurringTaskRequest.class))
                    .isInstanceOf(BoardApiException.class);
        }

        assertThatThrownBy(() -> mapper.readValue("{\"unknown\":1}", PatchAutomationRuleRequest.class))
                .isInstanceOf(BoardApiException.class);
        assertThatThrownBy(() -> mapper.readValue("{\"defaultStoryPoints\":5.0}", PatchTaskTemplateRequest.class))
                .isInstanceOf(BoardApiException.class);
        assertThatThrownBy(() -> mapper.readValue("{\"intervalValue\":\"2\"}", PatchRecurringTaskRequest.class))
                .isInstanceOf(BoardApiException.class);
    }

    @Test
    void advancesRecurringSlotsStrictlyPastNowEvenAfterLongDowntime() {
        Instant now = Instant.parse("2026-12-13T10:00:00Z");

        Instant dailyNext = BoardRecurringTaskService.advanceToFutureSlot(
                io.devflow.board.internal.entity.RecurringCadence.DAILY, 3, null, null,
                Instant.parse("2026-11-01T09:00:00Z"), now);
        assertThat(dailyNext).isAfter(now);
        assertThat(dailyNext).isEqualTo(Instant.parse("2026-12-16T09:00:00Z"));

        Instant weeklyNext = BoardRecurringTaskService.advanceToFutureSlot(
                io.devflow.board.internal.entity.RecurringCadence.WEEKLY, 2, 1, null,
                Instant.parse("2026-10-05T08:30:00Z"), now);
        assertThat(weeklyNext).isAfter(now);
        assertThat(weeklyNext).isEqualTo(Instant.parse("2026-12-14T08:30:00Z"));

        Instant monthlyNext = BoardRecurringTaskService.advanceToFutureSlot(
                io.devflow.board.internal.entity.RecurringCadence.MONTHLY, 1, null, 28,
                Instant.parse("2026-01-28T07:00:00Z"), now);
        assertThat(monthlyNext).isAfter(now);
        assertThat(monthlyNext).isEqualTo(Instant.parse("2026-12-28T07:00:00Z"));

        // Manually misaligned initial WEEKLY/MONTHLY dates land on the first aligned future slot without skipping it
        Instant misalignedWeekly = BoardRecurringTaskService.advanceToFutureSlot(
                io.devflow.board.internal.entity.RecurringCadence.WEEKLY, 1, 5, null,
                Instant.parse("2026-12-13T09:00:00Z"), now); // Sunday -> Friday 2026-12-18 (> now)
        assertThat(misalignedWeekly).isEqualTo(Instant.parse("2026-12-18T09:00:00Z"));

        Instant misalignedMonthly = BoardRecurringTaskService.advanceToFutureSlot(
                io.devflow.board.internal.entity.RecurringCadence.MONTHLY, 1, null, 20,
                Instant.parse("2026-12-10T09:00:00Z"), now); // 10th -> 20th Dec 2026 (> now)
        assertThat(misalignedMonthly).isEqualTo(Instant.parse("2026-12-20T09:00:00Z"));
    }
}
