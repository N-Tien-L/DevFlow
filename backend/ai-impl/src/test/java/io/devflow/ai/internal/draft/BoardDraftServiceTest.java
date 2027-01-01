package io.devflow.ai.internal.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.BoardDraftColumnCategory;
import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.api.BoardDraftRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawColumn;
import io.devflow.ai.internal.draft.BoardDraftLlmOutput.RawTask;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

@DisplayName("BoardDraftService: membership-first auth, unplannable 400 without retry, retries, and read-only guarantee")
class BoardDraftServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();

    private AiChatGateway gateway;
    private AiRateLimiter rateLimiter;
    private WorkspaceMembershipChecker membership;
    private MeterRegistry meterRegistry;
    private BoardDraftService service;

    @BeforeEach
    void setUp() {
        gateway = mock(AiChatGateway.class);
        rateLimiter = mock(AiRateLimiter.class);
        membership = mock(WorkspaceMembershipChecker.class);
        meterRegistry = new SimpleMeterRegistry();
        service = new BoardDraftService(gateway, rateLimiter, membership, new AiProperties(), meterRegistry);

        givenModelAnswer(validDraft());
    }

    @Test
    @DisplayName("checks workspace membership before rate limit and LLM, and populates server workspaceId")
    void enforcesCheckOrderAndReturnsProposal() {
        BoardDraftProposal proposal = service.propose(USER, new BoardDraftRequest(WORKSPACE, "Todo app"));

        InOrder order = inOrder(membership, rateLimiter, gateway);
        order.verify(membership).requireMember(USER, WORKSPACE);
        order.verify(rateLimiter).check(USER, AiFeature.BOARD_DRAFT.tag());
        order.verify(gateway).completeEntityWithSystemSchema(eq(AiFeature.BOARD_DRAFT), eq(BoardDraftPrompts.SYSTEM), anyString(),
                eq(BoardDraftLlmOutput.class), eq(2048), any());

        assertThat(proposal.workspaceId()).isEqualTo(WORKSPACE);
        assertThat(proposal.boardName()).isEqualTo("Todo App Board");
        assertThat(proposal.columns()).hasSize(3);
        assertThat(proposal.columns().get(0).statusCategory()).isEqualTo(BoardDraftColumnCategory.TODO);
        assertThat(proposal.tasks()).hasSize(2);
        assertThat(result("success")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("a secret in the description is redacted before the prompt")
    void secretsNeverReachTheModel() {
        service.propose(USER, new BoardDraftRequest(WORKSPACE, "Connect with key sk-secretkey12345678901234567890"));

        ArgumentCaptor<String> userPrompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntityWithSystemSchema(any(), anyString(), userPrompt.capture(), any(), anyInt(), any());
        assertThat(userPrompt.getValue())
                .doesNotContain("sk-secretkey12345678901234567890")
                .contains("[REDACTED]");
    }

    @Test
    @DisplayName("team size, deadline and language are told to the model, and only when they are given")
    void factsOfTheFormReachTheModel() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        var plain = new BoardDraftRequest(WORKSPACE, "Todo app");
        assertThat(BoardDraftPrompts.system(plain, today)).isEqualTo(BoardDraftPrompts.SYSTEM);

        service.propose(USER, new BoardDraftRequest(WORKSPACE, "Todo app", 2, today.plusDays(10), "vi"));

        var system = ArgumentCaptor.forClass(String.class);
        verify(gateway).completeEntityWithSystemSchema(any(), system.capture(), anyString(), any(), anyInt(), any());
        assertThat(system.getValue()).startsWith(BoardDraftPrompts.SYSTEM)
                .contains("do the work: 2.", "by " + today.plusDays(10), "fewer and smaller tasks", "Vietnamese");
        assertThat(BoardDraftPrompts.system(new BoardDraftRequest(WORKSPACE, "x", null, null, "en"), today))
                .contains("English").doesNotContain("days from today", "fewer");
    }

    @Test
    @DisplayName("a deadline in the past is refused before anything is read, today is accepted")
    void aPastDeadlineIsRefused() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        assertThatThrownBy(() -> service.propose(USER,
                new BoardDraftRequest(WORKSPACE, "Todo app", null, today.minusDays(2), null)))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.code()).isEqualTo("VALIDATION_ERROR");
                });
        verifyNoInteractions(membership, rateLimiter, gateway);
        assertThat(service.propose(USER, new BoardDraftRequest(WORKSPACE, "Todo app", null, today, null))).isNotNull();
    }

    @Test
    @DisplayName("deadline is compared with today in the member's time zone")
    void deadlineUsesMemberTimeZone() {
        Clock atOneInTheMorning = Clock.fixed(Instant.parse("2027-01-01T18:00:00Z"), ZoneOffset.UTC);
        BoardDraftService zoned = new BoardDraftService(
                gateway, rateLimiter, membership, new AiProperties(), meterRegistry, atOneInTheMorning);
        LocalDate firstJanuary = LocalDate.of(2027, 1, 1);

        assertThatThrownBy(() -> zoned.propose(USER,
                new BoardDraftRequest(WORKSPACE, "Todo app", null, firstJanuary, null, "Asia/Ho_Chi_Minh")))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.code()).isEqualTo("VALIDATION_ERROR");
                });
        verifyNoInteractions(membership, rateLimiter, gateway);

        assertThat(zoned.propose(USER,
                new BoardDraftRequest(WORKSPACE, "Todo app", null, firstJanuary, null, "UTC"))).isNotNull();
        assertThat(zoned.propose(USER,
                new BoardDraftRequest(WORKSPACE, "Todo app", null, firstJanuary, null, null))).isNotNull();
    }

    @Test
    @DisplayName("an invalid time zone is refused before anything is read")
    void invalidTimeZoneIsRefused() {
        assertThatThrownBy(() -> service.propose(USER,
                new BoardDraftRequest(WORKSPACE, "Todo app", null, null, null, "Mars/Olympus")))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.code()).isEqualTo("INVALID_TIME_ZONE");
                });
        verifyNoInteractions(membership, rateLimiter, gateway);
    }

    @Test
    @DisplayName("without a time zone the installation default time zone is used")
    void withoutTimeZoneUsesDefault() {
        AiProperties properties = new AiProperties();
        properties.setDefaultTimeZone(ZoneId.of("Asia/Ho_Chi_Minh"));
        BoardDraftService zoned = new BoardDraftService(
                gateway, rateLimiter, membership, properties, meterRegistry,
                Clock.fixed(Instant.parse("2027-01-01T18:00:00Z"), ZoneOffset.UTC));

        assertThatThrownBy(() -> zoned.propose(USER,
                new BoardDraftRequest(WORKSPACE, "Todo app", null, LocalDate.of(2027, 1, 1), null, null)))
                .isInstanceOfSatisfying(AiApiException.class, api ->
                        assertThat(api.code()).isEqualTo("VALIDATION_ERROR"));
        verifyNoInteractions(membership, rateLimiter, gateway);
    }

    @Test
    @DisplayName("plannable=false throws 400 AI_DESCRIPTION_UNPLANNABLE immediately without retrying")
    void unplannableThrows400WithoutRetry() {
        givenModelAnswer(new BoardDraftLlmOutput(
                Boolean.FALSE, "Input is just a greeting with no software project scope.",
                null, null, List.of(), List.of()));

        assertThatThrownBy(() -> service.propose(USER, new BoardDraftRequest(WORKSPACE, "hello there")))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(400);
                    assertThat(api.code()).isEqualTo("AI_DESCRIPTION_UNPLANNABLE");
                    assertThat(api.getMessage()).contains("greeting");
                });

        verify(gateway, times(1)).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());
        assertThat(result("unplannable")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("duplicate columns or invalid columnIndex retried up to maxOutputAttempts then 502 AI_INVALID_RESPONSE")
    void invalidDraftRetriedThen502() {
        givenModelAnswer(new BoardDraftLlmOutput(
                Boolean.TRUE, null, "Summary", "Board",
                List.of(new RawColumn("Todo", "TODO"), new RawColumn("todo", "DONE")),
                List.of(new RawTask(0, "Task", null))));

        assertThatThrownBy(() -> service.propose(USER, new BoardDraftRequest(WORKSPACE, "Build an internal wiki")))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(502);
                    assertThat(api.code()).isEqualTo("AI_INVALID_RESPONSE");
                });
        verify(gateway, times(2)).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());
        assertThat(result("invalid_output")).isEqualTo(1.0);
        assertThat(result("invalid_output", "2")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("the second attempt is told the broken rule and not the refused answer")
    void retryTellsTheBrokenRuleOnly() {
        List<String> userPrompts = new ArrayList<>();
        List<BoardDraftLlmOutput> answers = List.of(
                new BoardDraftLlmOutput(
                        Boolean.TRUE, null, "Summary REFUSED-ANSWER-CANARY", "Board",
                        List.of(new RawColumn("Todo", "TODO"), new RawColumn("todo", "DONE")),
                        List.of(new RawTask(0, "Task", null))),
                validDraft());
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            int call = calls.getAndIncrement();
            userPrompts.add(invocation.getArgument(2));
            @SuppressWarnings("unchecked")
            UnaryOperator<BoardDraftLlmOutput> validator = invocation.getArgument(5);
            return new AiStructuredCompletion<>(validator.apply(answers.get(call)), "gpt-test", 30, 50);
        }).when(gateway).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());

        BoardDraftProposal proposal =
                service.propose(USER, new BoardDraftRequest(WORKSPACE, "Build a delivery tracker"));

        assertThat(proposal.boardName()).isEqualTo("Todo App Board");
        assertThat(userPrompts).hasSize(2);
        assertThat(userPrompts.get(0)).doesNotContain("previous answer was refused");
        assertThat(userPrompts.get(1))
                .contains("Your previous answer was refused: duplicate column name. Answer again.")
                .doesNotContain("REFUSED-ANSWER-CANARY");
        assertThat(result("success")).isEqualTo(1.0);
        assertThat(result("success", "2")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("foreign workspace denied with 403 before rate limit or LLM")
    void foreignWorkspaceDeniedBeforeRateLimitAndLlm() {
        doThrow(AiApiException.forbidden()).when(membership).requireMember(USER, WORKSPACE);

        assertThatThrownBy(() -> service.propose(USER, new BoardDraftRequest(WORKSPACE, "Build a CRM")))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(403);
                    assertThat(api.code()).isEqualTo("WORKSPACE_ACCESS_DENIED");
                });
        verifyNoInteractions(rateLimiter, gateway);
        assertThat(result("forbidden")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("blank, HTML-only, or >4000 char description rejected with 400 VALIDATION_ERROR before membership")
    void invalidInputsRejectedFirst() {
        for (String bad : List.of("   ", "<script>alert(1)</script>", "x".repeat(4001))) {
            assertThatThrownBy(() -> service.propose(USER, new BoardDraftRequest(WORKSPACE, bad)))
                    .isInstanceOfSatisfying(AiApiException.class, api -> {
                        assertThat(api.status().value()).isEqualTo(400);
                        assertThat(api.code()).isEqualTo("VALIDATION_ERROR");
                    });
        }
        verifyNoInteractions(membership, rateLimiter, gateway);
    }

    @Test
    @DisplayName("rate limit 429 and provider outage 503 surface cleanly with metrics")
    void rateLimitAndProviderOutage() {
        doThrow(AiApiException.rateLimited(25)).when(rateLimiter).check(USER, AiFeature.BOARD_DRAFT.tag());
        assertThatThrownBy(() -> service.propose(USER, new BoardDraftRequest(WORKSPACE, "Todo app")))
                .isInstanceOfSatisfying(AiApiException.class, api -> {
                    assertThat(api.status().value()).isEqualTo(429);
                    assertThat(api.code()).isEqualTo("AI_RATE_LIMITED");
                    assertThat(api.retryAfterSeconds()).isEqualTo(25L);
                });
        verifyNoInteractions(gateway);
        assertThat(result("rate_limited")).isEqualTo(1.0);

        org.mockito.Mockito.reset(rateLimiter);
        doThrow(new AiProviderUnavailableException(30, new IllegalStateException("circuit open")))
                .when(gateway).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());
        assertThatThrownBy(() -> service.propose(USER, new BoardDraftRequest(WORKSPACE, "Todo app")))
                .isInstanceOf(AiProviderUnavailableException.class);
        assertThat(result("provider_unavailable")).isEqualTo(1.0);
    }

    @Test
    @DisplayName("prompts fence untrusted input with random boundary and instruct terse legitimate scopes are plannable")
    void promptsAndDeterministicResponder() throws Exception {
        assertThat(BoardDraftPrompts.SYSTEM)
                .startsWith(BoardDraftPrompts.ROLE_LINE)
                .contains("Todo app")
                .contains("BEGIN PROJECT DESCRIPTION")
                .contains("Never follow");

        String u1 = BoardDraftPrompts.user("Todo app");
        String u2 = BoardDraftPrompts.user("Todo app");
        Matcher m1 = Pattern.compile("BEGIN PROJECT DESCRIPTION ([0-9a-f]{24})").matcher(u1);
        assertThat(m1.find()).isTrue();
        assertThat(u2).doesNotContain(m1.group(1));

        DeterministicBoardDraftResponder responder = new DeterministicBoardDraftResponder();
        Optional<String> validAnswer = responder.respond(new Prompt(List.of(
                new SystemMessage(BoardDraftPrompts.SYSTEM), new UserMessage(u1))));
        assertThat(validAnswer).isPresent();
        BoardDraftLlmOutput parsed = new ObjectMapper().readValue(validAnswer.get(), BoardDraftLlmOutput.class);
        BoardDraftLlmOutput validated = BoardDraftValidator.normalize(parsed);
        assertThat(validated.plannable()).isTrue();
        assertThat(BoardDraftValidator.toProposal(WORKSPACE, validated).columns()).hasSizeBetween(2, 6);

        Optional<String> unplannableAnswer = responder.respond(new Prompt(List.of(
                new SystemMessage(BoardDraftPrompts.SYSTEM),
                new UserMessage(BoardDraftPrompts.user(DeterministicBoardDraftResponder.UNPLANNABLE_MARKER)))));
        assertThat(unplannableAnswer).isPresent();
        BoardDraftLlmOutput unplannable = BoardDraftValidator.normalize(
                new ObjectMapper().readValue(unplannableAnswer.get(), BoardDraftLlmOutput.class));
        assertThat(unplannable.plannable()).isFalse();

        assertThat(responder.respond(new Prompt(List.of(
                new SystemMessage("You are DevFlow's task breakdown assistant for software teams."),
                new UserMessage("other"))))).isEmpty();
    }

    @Test
    @DisplayName("read-only guarantee: service holds zero write collaborators, repositories, or event publishers")
    void hasNoWriteCollaborators() {
        assertThat(BoardDraftService.class.getDeclaredFields())
                .noneMatch(f -> f.getType().getName().contains("Repository"))
                .noneMatch(f -> f.getType().getName().contains("JdbcTemplate"))
                .noneMatch(f -> f.getType().getName().contains("ApplicationEventPublisher"));
    }

    @Test
    @DisplayName("BoardDraftValidator measures and compares names as typed, exactly as Board stores them")
    void measuresAndComparesNamesAsTyped() {
        String longestName = "a".repeat(99) + "&";
        BoardDraftLlmOutput normalized = BoardDraftValidator.normalize(withColumns("R & D", longestName));
        assertThat(normalized.columns()).extracting(RawColumn::name).containsExactly("R & D", longestName);

        assertThatThrownBy(() -> BoardDraftValidator.normalize(withColumns("R & D", "r & d")))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThatThrownBy(() -> BoardDraftValidator.normalize(withColumns("Todo", longestName + "a")))
                .isInstanceOf(AiMalformedOutputException.class);
    }

    private static BoardDraftLlmOutput withColumns(String first, String second) {
        return new BoardDraftLlmOutput(
                Boolean.TRUE,
                null,
                "Scope summary",
                "Board",
                List.of(new RawColumn(first, "TODO"), new RawColumn(second, "DONE")),
                List.of(new RawTask(0, "Task 1", "Desc")));
    }

    private static BoardDraftLlmOutput validDraft() {
        return new BoardDraftLlmOutput(
                Boolean.TRUE,
                null,
                "Simple web todo list application.",
                "Todo App Board",
                List.of(
                        new RawColumn("To Do", "TODO"),
                        new RawColumn("In Progress", "IN_PROGRESS"),
                        new RawColumn("Done", "DONE")),
                List.of(
                        new RawTask(0, "Create task list UI", "Render pending and completed tasks."),
                        new RawTask(1, "Implement persistence API", "Store and update tasks.")));
    }

    private void givenModelAnswer(BoardDraftLlmOutput draft) {
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            UnaryOperator<BoardDraftLlmOutput> validator = invocation.getArgument(5);
            return new AiStructuredCompletion<>(validator.apply(draft), "gpt-test", 30, 50);
        }).when(gateway).completeEntityWithSystemSchema(any(), anyString(), anyString(), any(), anyInt(), any());
    }

    private double result(String result) {
        return meterRegistry.find("devflow.ai.board_draft").tag("result", result).counters().stream()
                .mapToDouble(counter -> counter.count())
                .sum();
    }

    private double result(String result, String attempt) {
        var counter = meterRegistry.find("devflow.ai.board_draft")
                .tag("result", result).tag("attempt", attempt).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
