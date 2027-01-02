package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.DeadlineRisks;
import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectAnswer.AiState;
import io.devflow.ai.api.ProjectAnswer.Kind;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.ai.api.ProjectHome;
import io.devflow.ai.api.ProjectQuestionRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.ProjectGitFacts;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class ProjectAskServiceTest {
    private static final Instant NOW = Instant.parse("2027-01-01T03:00:00Z");
    private static final UUID ME = UUID.randomUUID();
    private static final UUID LAN = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID SPRINT = UUID.randomUUID();
    /** No rule can read this one in full. */
    private static final String ODD = "Lan đang giữ mấy task trễ mà quan trọng nhất vậy ta, kiểu cần xử lý trước á";

    private final BoardApi board = mock(BoardApi.class);
    private final GitCiApi git = mock(GitCiApi.class);
    private final AuthApi auth = mock(AuthApi.class);
    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final AiChatGateway gateway = mock(AiChatGateway.class);
    private final AiRateLimiter limit = mock(AiRateLimiter.class);
    private final AiProperties properties = new AiProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private ProjectAskService service;

    @BeforeEach
    void setUp() {
        properties.getProjectAsk().setEnabled(true);
        when(board.findProjectFacts(WORKSPACE)).thenReturn(facts(true));
        when(git.findProjectGitFacts(WORKSPACE)).thenReturn(new ProjectGitFacts(true, List.of()));
        when(auth.findUsers(any())).thenReturn(Map.of(ME, new UserSummary(ME, "me@example.test", "Tiến Lâm"),
                LAN, new UserSummary(LAN, "lan@example.test", "Hoàng Lan")));
        service = new ProjectAskService(board, git, auth, membership, new AskModel(gateway, properties),
                new RiskLabels(new DeadlineRiskRules(properties), (RiskData.Pace) null, properties), limit,
                properties, meters, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void aLookupCallsNoModelAndUsesNoAiTurn() {
        ProjectAnswer answer = service.answer(ME, ask("việc quá hạn"));

        assertThat(answer.kind()).isEqualTo(Kind.LIST);
        assertThat(answer.list().tasks()).extracting(ProjectAnswer.Task::key).containsExactly("T-1");
        assertThat(answer.ai().state()).isEqualTo(AiState.NOT_USED);
        verifyNoInteractions(gateway, limit);
    }

    // --- Rules only, for coding agents ---

    @Test
    void rulesAnswerAnAgentWithoutTheModel() {
        String text = service.answerByRules(ME, WORKSPACE, "Which tasks are overdue?", "UTC").orElseThrow();

        assertThat(text).startsWith("1 task matches, 1 overdue.").contains("T-1 Payment fails", "Conditions: ");
        verifyNoInteractions(gateway, limit);
        assertThat(meters.counter("devflow.ai.mcp_query", "path", "rules").count()).isEqualTo(1);
    }

    @Test
    void anOpenQuestionIsLeftToTheCaller() {
        assertThat(service.answerByRules(ME, WORKSPACE, ODD, null)).isEmpty();
        assertThat(service.answerByRules(ME, WORKSPACE, "hello", null)).isEmpty();
        verifyNoInteractions(gateway, limit);
        assertThat(meters.counter("devflow.ai.mcp_query", "path", "model").count()).isEqualTo(2);
    }

    @Test
    void switchedOffOrTooLargeTheRulesLeaveEveryQuestion() {
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(2001, List.of(), List.of(), List.of(), List.of()));
        assertThat(service.answerByRules(ME, WORKSPACE, "Which tasks are overdue?", null)).isEmpty();

        properties.getProjectAsk().setEnabled(false);
        org.mockito.Mockito.clearInvocations(board);
        assertThat(service.answerByRules(ME, WORKSPACE, "Which tasks are overdue?", null)).isEmpty();
        verifyNoInteractions(board, gateway);
    }

    @Test
    void whatTheRulesCannotReadOrMayNotAnswerNowIsLeftToTheCaller() {
        for (int i = 0; i < 60; i++) service.answerByRules(ME, WORKSPACE, "Which tasks are overdue?", null);
        assertThat(service.answerByRules(ME, WORKSPACE, "Which tasks are overdue?", null)).as("limit").isEmpty();

        when(auth.findUsers(any())).thenThrow(new IllegalStateException("down"));
        assertThat(service.answerByRules(LAN, WORKSPACE, "Which tasks are overdue?", null)).as("names").isEmpty();
        when(board.findProjectFacts(WORKSPACE)).thenThrow(new IllegalStateException("down"));
        assertThat(service.answerByRules(LAN, WORKSPACE, ODD, null)).as("facts").isEmpty();
        verifyNoInteractions(gateway);
    }

    @Test
    void rulesRefuseAnOutsiderAndBadInputBeforeAnyRead() {
        assertCode("AI_QUESTION_REQUIRED", () -> service.answerByRules(ME, WORKSPACE, " ", null));
        assertCode("AI_QUESTION_TOO_LONG", () -> service.answerByRules(ME, WORKSPACE, "x".repeat(1001), null));
        assertCode("INVALID_TIME_ZONE", () -> service.answerByRules(ME, WORKSPACE, "overdue tasks", "Mars/One"));
        doThrow(AiApiException.forbidden()).when(membership).requireMember(ME, WORKSPACE);
        assertCode("WORKSPACE_ACCESS_DENIED", () -> service.answerByRules(ME, WORKSPACE, "overdue tasks", null));
        verifyNoInteractions(board, git, auth, gateway);
    }

    @Test
    void anOutsiderLearnsNothing() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(ME, WORKSPACE);

        assertThatThrownBy(() -> service.answer(ME, ask("việc quá hạn"))).isInstanceOf(AiApiException.class);
        assertThatThrownBy(() -> service.home(ME, WORKSPACE, null, null)).isInstanceOf(AiApiException.class);
        assertThatThrownBy(() -> service.explain(ME, ask(null))).isInstanceOf(AiApiException.class);
        verifyNoInteractions(board, git, auth, gateway);
    }

    @Test
    void aBoardOfAnotherWorkspaceIsNotFound() {
        assertCode("BOARD_NOT_FOUND", () -> service.home(ME, WORKSPACE, UUID.randomUUID(), null));
    }

    @Test
    void switchedOffItReadsNothing() {
        properties.getProjectAsk().setEnabled(false);

        assertCode("AI_FEATURE_DISABLED", () -> service.answer(ME, ask("việc quá hạn")));
        assertCode("AI_FEATURE_DISABLED", () -> service.home(ME, WORKSPACE, null, null));
        verifyNoInteractions(membership, board, git, gateway);
    }

    @Test
    void theModelFillsTheFilterOfAnOddQuestionAndCodeFindsTheTasks() {
        modelReads(new AskedFilter("LIST", "Lan", null, null, "OVERDUE", null, null, null, null, null, null));

        ProjectAnswer answer = service.answer(ME, ask(ODD));

        assertThat(answer.kind()).isEqualTo(Kind.LIST);
        assertThat(answer.list().filter().assignee()).isEqualTo(LAN.toString());
        assertThat(answer.list().tasks()).extracting(ProjectAnswer.Task::key).containsExactly("T-1");
        assertThat(answer.ai().state()).isEqualTo(AiState.USED);
        var prompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntity(eq(AiFeature.PROJECT_FILTER), anyString(), prompt.capture(), any(), any(), any());
        assertThat(prompt.getValue()).doesNotContain("Payment fails", LAN.toString());
    }

    @Test
    void aNameTheModelMadeUpIsMissingAndNotDropped() {
        modelReads(new AskedFilter("LIST", "Nobody", null, null, "OVERDUE", null, null, null, null, null, null));

        ProjectAnswer answer = service.answer(ME, ask(ODD));

        assertThat(answer.kind()).isEqualTo(Kind.MISSING);
        assertThat(answer.missing()).isEqualTo(ProjectAnswer.Missing.PERSON);
    }

    @Test
    void anUnusableOrAbsentModelStillGivesAnAnswer() {
        when(gateway.completeEntity(any(), anyString(), anyString(), any(), any(), any()))
                .thenThrow(new AiMalformedOutputException("bad"))
                .thenThrow(new AiProviderUnavailableException(5, null));

        ProjectAnswer unusable = service.answer(ME, ask(ODD));
        ProjectAnswer down = service.answer(ME, ask(ODD));

        assertThat(unusable.kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(unusable.ai().state()).isEqualTo(AiState.USED);
        assertThat(down.kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(down.ai().state()).isEqualTo(AiState.UNAVAILABLE);
    }

    @Test
    void withoutTurnsLeftLookupsStillWork() {
        doThrow(AiApiException.rateLimited(42)).when(limit).check(any(), any());

        ProjectAnswer odd = service.answer(ME, ask(ODD));

        assertThat(odd.kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(odd.ai()).isEqualTo(new ProjectAnswer.Ai(AiState.LIMITED, 42L));
        assertThat(service.answer(ME, ask("việc quá hạn")).kind()).isEqualTo(Kind.LIST);
        verifyNoInteractions(gateway);
    }

    @Test
    void aGreetingIsAnsweredWithoutReadingTheProject() {
        ProjectAnswer answer = service.answer(ME, ask("xin chào"));

        assertThat(answer.kind()).isEqualTo(Kind.GREETING);
        assertThat(answer.ai()).isEqualTo(ProjectAnswer.Ai.NOT_USED);
        verifyNoInteractions(board, git, auth, gateway, limit);
    }

    @Test
    void anOutsiderIsRefusedEvenForAGreeting() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(ME, WORKSPACE);

        assertCode("WORKSPACE_ACCESS_DENIED", () -> service.answer(ME, ask("xin chào")));
        verifyNoInteractions(board, git, auth, gateway, limit);
    }

    @Test
    void aPlanningRequestIsPlanningWhileItIsOn() {
        properties.getPlanning().setEnabled(true);

        ProjectAnswer answer = service.answer(ME, ask("Chia task cho tính năng thanh toán"));

        assertThat(answer.kind()).isEqualTo(Kind.PLAN);
        assertThat(answer.ai()).isEqualTo(ProjectAnswer.Ai.NOT_USED);
        verifyNoInteractions(gateway, limit);
    }

    @Test
    void aPlanningRequestStaysWithTheOldChatWhenPlanningIsOff() {
        properties.getPlanning().setEnabled(false);

        assertThat(service.answer(ME, ask("Chia task cho tính năng thanh toán")).kind()).isEqualTo(Kind.CHAT);
        verifyNoInteractions(gateway, limit);
    }

    @Test
    void withoutGitNothingAboutCiIsClaimed() {
        when(git.findProjectGitFacts(WORKSPACE)).thenThrow(new IllegalStateException("down"));

        assertCode("GITCI_DATA_UNAVAILABLE", () -> service.answer(ME, ask("việc có CI đỏ")));
        ProjectAnswer overdue = service.answer(ME, ask("việc quá hạn"));
        assertThat(overdue.gitKnown()).isFalse();
        assertThat(overdue.list().total()).isEqualTo(1);
        assertThat(service.home(ME, WORKSPACE, null, null).gitKnown()).isFalse();
    }

    @Test
    void aCutListIsRefusedInsteadOfCountedWrong() {
        ProjectFacts whole = facts(true);
        when(board.findProjectFacts(WORKSPACE)).thenReturn(
                new ProjectFacts(9, whole.boards(), whole.sprints(), whole.tasks(), whole.changes()));

        assertCode("AI_PROJECT_TOO_LARGE", () -> service.home(ME, WORKSPACE, null, null));
    }

    @Test
    void anEmptyProjectHasEmptyAnswers() {
        when(board.findProjectFacts(WORKSPACE)).thenReturn(
                new ProjectFacts(0, List.of(), List.of(), List.of(), List.of()));

        assertThat(service.home(ME, WORKSPACE, null, null).overdue()).isZero();
        assertThat(service.answer(ME, ask("việc quá hạn")).list().total()).isZero();
        assertThat(service.answer(ME, ask("sprint này có kịp không")).missing())
                .isEqualTo(ProjectAnswer.Missing.SPRINT);
        assertCode("AI_NO_ACTIVE_SPRINT", () -> service.explain(ME, ask(null)));
        verify(limit, never()).check(any(), any());
    }

    @Test
    void figuresCostNothingAndTheExplanationCostsOneTurn() {
        when(gateway.completeEntity(eq(AiFeature.PROJECT_EXPLANATION), anyString(), anyString(), any(), any(), any()))
                .thenReturn(new AiStructuredCompletion<>(new AskModel.Explained("T-1 decides it."), "m", 1, 1));

        ProjectAnswer answer = service.answer(ME, ask("sprint này có kịp không"));
        assertThat(answer.kind()).isEqualTo(Kind.JUDGEMENT);
        assertThat(answer.figures().total()).isEqualTo(2);
        verifyNoInteractions(gateway, limit);

        assertThat(service.explain(ME, ask(null)).text()).isEqualTo("T-1 decides it.");
        verify(limit).check(ME, AiFeature.PROJECT_EXPLANATION.tag());
    }

    @Test
    void anExplanationAboutAnUnknownTaskIsRejected() {
        var given = java.util.Set.of("T-1");

        assertThat(AskModel.checked(new AskModel.Explained("T-1 is late."), given).text()).isEqualTo("T-1 is late.");
        assertThatThrownBy(() -> AskModel.checked(new AskModel.Explained("T-99 is late."), given))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThatThrownBy(() -> AskModel.checked(new AskModel.Explained(" "), given))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThatThrownBy(() -> AskModel.checked(new AskModel.Explained("x".repeat(901)), given))
                .isInstanceOf(AiMalformedOutputException.class);
    }

    @Test
    void aFilterFromTheClientIsAppliedAsItIs() {
        var filter = new ProjectFilter(LAN.toString(), "OPEN", null, null, null, null, null, null, null, null);

        ProjectAnswer answer = service.answer(ME,
                new ProjectQuestionRequest(WORKSPACE, BOARD, null, filter, null, null, "en"));

        assertThat(answer.list().filter()).isEqualTo(filter);
        assertThat(answer.list().total()).isEqualTo(1);
        assertCode("AI_QUESTION_REQUIRED", () -> service.answer(ME, ask("  ")));
    }

    @Test
    void countsWhyTheModelCouldNotReadAQuestion(CapturedOutput logs) {
        modelReads(new AskedFilter("OTHER", null, null, null, null, null, null, null, null, null, null));
        service.answer(ME, ask(ODD));
        assertThat(counted("off_topic")).isEqualTo(1);
        modelReads(new AskedFilter("LIST", null, null, "HUGE", null, null, null, null, null, null, null));
        service.answer(ME, ask(ODD));
        modelReads(new AskedFilter("LIST", null, null, null, null, "Sprint 99", null, null, null, null, null));
        service.answer(ME, ask(ODD));
        assertThat(counted("unknown_value")).isEqualTo(2);
        modelReads(new AskedFilter("LIST", null, "DONE", null, "OVERDUE", null, null, null, null, null, null));
        service.answer(ME, ask(ODD));
        modelReads(new AskedFilter("CHANGES", "Lan", null, null, null, null, null, null, null, null, null));
        service.answer(ME, ask(ODD));
        assertThat(counted("contradictory")).isEqualTo(2);
        when(gateway.completeEntity(any(), anyString(), anyString(), any(), any(), any()))
                .thenThrow(new AiMalformedOutputException("bad"));
        service.answer(ME, ask(ODD));
        assertThat(counted("malformed")).isEqualTo(1);
        service.answer(ME, ask("việc quá hạn"));
        assertThat(counted("none")).isEqualTo(1);

        assertThat(meters.getMeters()).flatExtracting(meter -> meter.getId().getTags())
                .extracting(tag -> tag.getValue()).doesNotContain(ODD);
        assertThat(logs.getAll()).doesNotContain(ODD);
    }

    private double counted(String reason) {
        return meters.find("devflow.ai.project_ask").tag("reason", reason).counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
    }

    /** No rule can read this follow-up. */
    private static final String ODD_FOLLOW_UP = "trong mớ đó cái nào gắt nhất thì lôi ra coi";

    private static ProjectQuestionRequest followUp(ProjectFilter previous) {
        return new ProjectQuestionRequest(WORKSPACE, null, ODD_FOLLOW_UP, null, previous, "Asia/Ho_Chi_Minh", "vi");
    }

    private static AskedFilter urgent(Boolean followUp) {
        return new AskedFilter("LIST", null, null, "URGENT", null, null, null, null, null, null, null, followUp);
    }

    @Test
    void theModelSeesOnlyTheShapeOfThePreviousConditions() {
        modelReads(urgent(true));

        service.answer(ME, followUp(new ProjectFilter(LAN.toString(), "OPEN", "HIGH_UP", "OVERDUE", SPRINT.toString(),
                "CI_FAILED", "YES", null, "Backend", "Payment fails")));

        var system = ArgumentCaptor.forClass(String.class);
        var user = ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntity(eq(AiFeature.PROJECT_FILTER), system.capture(), user.capture(), any(), any(),
                any());
        assertThat(user.getValue()).contains(
                "person=SET, status=OPEN, priority=HIGH_UP, due=OVERDUE, sprint=SET, code=CI_FAILED, blocked=true, "
                        + "label=SET, text=SET");
        assertThat(system.getValue() + user.getValue()).doesNotContain(LAN.toString(), SPRINT.toString(), "Hoàng Lan",
                "Backend", "Payment fails");
    }

    @Test
    void anUnusualFollowUpKeepsTheConditionsItDoesNotMention() {
        modelReads(urgent(true));

        ProjectAnswer answer = service.answer(ME, followUp(
                new ProjectFilter(LAN.toString(), "OPEN", null, null, null, null, null, null, null, null)));

        assertThat(answer.list().filter()).isEqualTo(
                new ProjectFilter(LAN.toString(), "OPEN", "URGENT", null, null, null, null, null, null, null));
        assertThat(answer.list().changed()).containsExactly("priority");
    }

    @Test
    void aNewQuestionKeepsNothingOfThePreviousAnswer() {
        modelReads(urgent(false));

        ProjectAnswer answer = service.answer(ME, followUp(
                new ProjectFilter(LAN.toString(), "OPEN", null, null, null, null, null, null, null, null)));

        assertThat(answer.list().filter()).isEqualTo(
                new ProjectFilter(null, null, "URGENT", null, null, null, null, null, null, null));
        assertThat(answer.list().changed()).isEmpty();
    }

    @Test
    void aFollowUpThatNamesSomeoneElseReplacesThePersonAndKeepsTheStatus() {
        modelReads(new AskedFilter("LIST", "Tiến", null, null, null, "SET", null, null, null, "SET", "SET", true));

        ProjectAnswer answer = service.answer(ME, followUp(
                new ProjectFilter(LAN.toString(), "IN_PROGRESS", null, null, null, null, null, null, null, null)));

        assertThat(answer.list().filter()).isEqualTo(
                new ProjectFilter(ME.toString(), "IN_PROGRESS", null, null, null, null, null, null, null, null));
        assertThat(answer.list().changed()).containsExactly("assignee");
    }

    @Test
    void anUnreachableModelLeavesAFollowUpUnanswered() {
        when(gateway.completeEntity(any(), anyString(), anyString(), any(), any(), any()))
                .thenThrow(new AiProviderUnavailableException(5, null));

        ProjectAnswer answer = service.answer(ME, followUp(
                new ProjectFilter(LAN.toString(), "OPEN", null, null, null, null, null, null, null, null)));

        assertThat(answer.kind()).isEqualTo(Kind.UNKNOWN);
        assertThat(answer.ai().state()).isEqualTo(AiState.UNAVAILABLE);
    }

    /** The mock runs the caller's check, as the gateway does. */
    private void modelExplains(String text) {
        when(gateway.completeEntity(eq(AiFeature.PROJECT_EXPLANATION), anyString(), anyString(), any(), any(), any()))
                .thenAnswer(call -> {
                    UnaryOperator<AskModel.Explained> check = call.getArgument(5);
                    return new AiStructuredCompletion<>(check.apply(new AskModel.Explained(text)), "m", 1, 1);
                });
    }

    private void assertShown(String text) {
        modelExplains(text);
        assertThat(service.explain(ME, ask(null)).text()).isEqualTo(text);
    }

    private void assertRefused(String text) {
        modelExplains(text);
        assertCode("AI_OUTPUT_INVALID", () -> service.explain(ME, ask(null)));
    }

    @Test
    void anExplanationHoldsOnlyGivenNumbers() {
        assertShown("2 tasks are left and 0% is done, with 2 days to go.");
        assertRefused("12 tasks are left.");
        assertShown("T-1 was due on 2026-12-29, so move it first.");
        assertShown("T-1 trễ từ ngày 29/12.");
        assertRefused("T-1 was due on 28/12.");
        assertShown("T-1 has been late since December 29th.");
        assertShown("T-1 trễ từ ngày 29 tháng 12.");
        // The month of a due date is not a figure, and neither is the number of a task key.
        assertRefused("29 tasks are left.");
    }

    @Test
    void numbersOfGivenTitlesAndTheShareDoneMayBeRepeated() {
        ProjectFacts whole = facts(true);
        var finished = new ProjectFacts.Task(UUID.randomUUID(), "T-57", "Old", BOARD, "DONE", List.of(ME), null,
                "LOW", null, SPRINT, NOW, List.of(), List.of());
        when(board.findProjectFacts(WORKSPACE)).thenReturn(new ProjectFacts(3, whole.boards(), whole.sprints(),
                List.of(task("T-1", "Import 350 customers", LAN, NOW.minusSeconds(3 * 86_400)), whole.tasks().get(1),
                        finished), List.of()));

        assertShown("33% is done. T-1 still has to import 350 customers.");
        assertRefused("40% is done.");
        assertRefused("57 tasks are left.");
    }

    private void modelReads(AskedFilter filter) {
        when(gateway.completeEntity(eq(AiFeature.PROJECT_FILTER), anyString(), anyString(), any(), any(), any()))
                .thenReturn(new AiStructuredCompletion<>(filter, "m", 1, 1));
    }

    private static void assertCode(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AiApiException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static ProjectQuestionRequest ask(String question) {
        return new ProjectQuestionRequest(WORKSPACE, null, question, null, null, "Asia/Ho_Chi_Minh", "vi");
    }

    private static ProjectFacts facts(boolean active) {
        return new ProjectFacts(2, List.of(new ProjectFacts.Board(BOARD, "Shop")),
                List.of(new ProjectFacts.Sprint(SPRINT, BOARD, "Sprint 4", active ? "ACTIVE" : "PLANNED",
                        LocalDate.of(2026, 12, 20), LocalDate.of(2027, 1, 3))),
                List.of(task("T-1", "Payment fails", LAN, NOW.minusSeconds(3 * 86_400)),
                        task("T-2", "Write the guide", ME, NOW.plusSeconds(9 * 86_400))), List.of());
    }

    private static ProjectFacts.Task task(String key, String title, UUID assignee, Instant due) {
        return new ProjectFacts.Task(UUID.randomUUID(), key, title, BOARD, "TODO", List.of(assignee), due, "MEDIUM",
                null, SPRINT, null, List.of(), List.of());
    }

    @Test
    void theModelsSprintNamesAreLookedUp() {
        var other = new ProjectFacts.Sprint(UUID.randomUUID(), UUID.randomUUID(), "Sprint 4", "ACTIVE", null, null);
        ProjectFacts one = facts(true);
        var both = new ProjectFacts(2, List.of(one.boards().getFirst(), new ProjectFacts.Board(other.boardId(), "Ops")),
                List.of(one.sprints().getFirst(), other), one.tasks(), List.of());
        when(board.findProjectFacts(WORKSPACE)).thenReturn(both);

        modelReads(new AskedFilter("LIST", null, null, null, null, "Sprint 4", null, null, null, null, null));
        assertThat(service.answer(ME, ask(ODD)).options()).hasSize(2);
        modelReads(new AskedFilter("LIST", null, null, null, null, "Sprint 99", null, null, null, null, null));
        assertThat(service.answer(ME, ask(ODD)).kind()).isEqualTo(Kind.UNKNOWN);
        modelReads(new AskedFilter("SPRINT_OUTLOOK", null, null, null, null, "Sprint 99", null, null, null, null, null));
        assertThat(service.answer(ME, ask(ODD)).kind()).isEqualTo(Kind.UNKNOWN);
        modelReads(new AskedFilter("SPRINT_OUTLOOK", null, null, "URGENT", null, null, null, null, null, null, null));
        assertThat(service.answer(ME, ask(ODD)).kind()).isEqualTo(Kind.UNKNOWN);
        modelReads(new AskedFilter("CHANGES", "Lan", null, null, null, null, null, null, null, null, null));
        assertThat(service.answer(ME, ask(ODD)).kind()).isEqualTo(Kind.UNKNOWN);
        modelReads(new AskedFilter("CHANGES", "", null, null, "null", null, null, false, false, null, null));
        assertThat(service.answer(ME, ask(ODD)).kind()).isEqualTo(Kind.CHANGES);
        modelReads(new AskedFilter("LIST", null, "DONE", null, "OVERDUE", null, null, null, null, null, null));
        assertThat(service.answer(ME, ask(ODD)).kind()).isEqualTo(Kind.UNKNOWN);
    }

    @Test
    void explainsTheSprintOfTheFigures() {
        when(gateway.completeEntity(eq(AiFeature.PROJECT_EXPLANATION), anyString(), anyString(), any(), any(), any()))
                .thenReturn(new AiStructuredCompletion<>(new AskModel.Explained("Fine."), "m", 1, 1));
        String shown = service.answer(ME, ask("sprint này có kịp không")).figures().sprintId().toString();

        assertThat(service.explain(ME, explain(shown)).text()).isEqualTo("Fine.");
        assertCode("AI_NO_ACTIVE_SPRINT", () -> service.explain(ME, explain(UUID.randomUUID().toString())));
    }

    private static ProjectQuestionRequest explain(String sprint) {
        return new ProjectQuestionRequest(WORKSPACE, null, null,
                new ProjectFilter(null, null, null, null, sprint, null, null, null, null, null), null, null, "vi");
    }

    @Test
    void anAssigneeWithoutANameIsCountedAndNotCalledUnassigned() {
        when(auth.findUsers(any())).thenReturn(Map.of(ME, new UserSummary(ME, "me@example.test", "Tiến Lâm")));

        assertThat(service.answer(ME, ask("việc quá hạn")).list().tasks()).singleElement().satisfies(task -> {
            assertThat(task.assignees()).isEmpty();
            assertThat(task.formerAssignees()).isEqualTo(1);
        });
    }

    @Test
    void theHomeListsTasksAtRiskWithoutCallingTheModel() {
        properties.getRiskLabels().setEnabled(true);

        ProjectHome home = service.home(ME, WORKSPACE, null, null);

        assertThat(home.atRisk()).isEqualTo(1);
        assertThat(home.atRiskTasks()).singleElement().satisfies(task -> {
            assertThat(task.key()).isEqualTo("T-1");
            assertThat(task.severity()).isEqualTo("HIGH");
            assertThat(task.reasons()).extracting(DeadlineRisks.Reason::code).containsExactly("OVERDUE");
        });
        verifyNoInteractions(gateway, limit);
    }

    @Test
    void withoutTheRiskLabelsFlagTheHomeHasNoRisks() {
        ProjectHome home = service.home(ME, WORKSPACE, null, null);

        assertThat(home.atRisk()).isZero();
        assertThat(home.atRiskTasks()).isEmpty();
    }
}
