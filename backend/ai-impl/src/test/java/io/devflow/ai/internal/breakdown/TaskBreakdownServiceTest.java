package io.devflow.ai.internal.breakdown;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.api.TaskBreakdownProposal.ProposedTask;
import io.devflow.ai.api.TaskBreakdownRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiChatGateway.StructuredAttemptFailure;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;

@DisplayName("TaskBreakdownService: repair retry, optional context, and observability")
class TaskBreakdownServiceTest {

    private AiChatGateway gateway;
    private AiRateLimiter rateLimiter;
    private WorkspaceMembershipChecker membership;
    private AiProperties properties;
    private SimpleMeterRegistry registry;
    private AiMetrics metrics;
    private BoardApi boardApi;
    private ObjectProvider<BoardApi> boardApiProvider;
    private TaskBreakdownService service;

    private UUID userId;
    private UUID workspaceId;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        gateway = mock(AiChatGateway.class);
        rateLimiter = mock(AiRateLimiter.class);
        membership = mock(WorkspaceMembershipChecker.class);
        properties = new AiProperties();
        registry = new SimpleMeterRegistry();
        metrics = new AiMetrics(new StaticListableBeanFactory(Map.of("meterRegistry", registry))
                .getBeanProvider(MeterRegistry.class));
        boardApi = mock(BoardApi.class);
        boardApiProvider = mock(ObjectProvider.class);
        service = new TaskBreakdownService(
                gateway, rateLimiter, membership, properties, new LogSanitizer(properties), metrics, boardApiProvider);
        userId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
    }

    @Test
    void succeedsOnFirstAttemptWithoutRetryOrBoardRead() {
        TaskBreakdownProposal expected = validProposal(3);
        stubGateway((attempt, validator, observer) ->
                new AiStructuredCompletion<>(validator.apply(expected), "gpt-test", 100, 50));

        TaskBreakdownProposal actual = service.propose(userId, workspaceId, "Add CSV export");

        assertThat(actual).isEqualTo(expected);
        verifyNoInteractions(boardApiProvider, boardApi);
        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Double> tempCaptor = ArgumentCaptor.forClass(Double.class);
        verify(gateway).completeEntity(eq(AiFeature.TASK_BREAKDOWN), systemCaptor.capture(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), eq(2048), tempCaptor.capture(), any(), any());
        assertThat(systemCaptor.getValue()).isSameAs(TaskBreakdownPrompts.SYSTEM);
        assertThat(userCaptor.getValue()).doesNotContain("BEGIN EXISTING TASKS", "Example 1 output:");
        assertThat(tempCaptor.getValue()).isNull();
        assertThat(repairRetries("validation_failed")).isZero();
        assertThat(repairRetries("invalid_json")).isZero();
        assertThat(wastedTokens("prompt")).isZero();
        assertThat(wastedTokens("completion")).isZero();
    }

    @Test
    void retriesWithExactHardDiagnosticsAndRedactedDraftOnValidationFailure() {
        String fakeSecret = "ghp_abcdefghijklmnopqrstuvwxyz123456";
        TaskBreakdownProposal invalid = new TaskBreakdownProposal(List.of(
                new ProposedTask("x".repeat(105), "Valid description.", List.of("Step 1")),
                new ProposedTask("Second", "Valid description.", List.of())));
        TaskBreakdownProposal valid = validProposal(3);

        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                try {
                    validator.apply(invalid);
                } catch (AiMalformedOutputException ex) {
                    observer.accept(new StructuredAttemptFailure(
                            "{\"subtasks\":[{\"title\":\"" + fakeSecret + "\"}]}", false, 120, 45));
                    throw ex;
                }
            }
            return new AiStructuredCompletion<>(validator.apply(valid), "gpt-test", 200, 60);
        });

        TaskBreakdownProposal result = service.propose(userId, workspaceId, "Add SSO login");

        assertThat(result).isEqualTo(valid);
        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Double> tempCaptor = ArgumentCaptor.forClass(Double.class);
        verify(gateway, times(2)).completeEntity(eq(AiFeature.TASK_BREAKDOWN), systemCaptor.capture(),
                userCaptor.capture(), eq(TaskBreakdownProposal.class), eq(2048), tempCaptor.capture(), any(), any());

        assertThat(tempCaptor.getAllValues()).containsExactly(null, 0.0);
        assertThat(systemCaptor.getAllValues().get(1))
                .contains("BEGIN PREVIOUS DRAFT <id>", "END PREVIOUS DRAFT <id>");
        String repairUser = userCaptor.getAllValues().get(1);
        assertThat(repairUser)
                .contains("[HARD] subtasks:", "[HARD] subtasks[0].title:", "[HARD] subtasks[1].checklist:", "[REDACTED]")
                .doesNotContain(fakeSecret)
                .doesNotContain("Example 1 output:");
        assertThat(repairRetries("validation_failed")).isEqualTo(1);
        assertThat(repairRetries("invalid_json")).isZero();
        assertThat(wastedTokens("prompt")).isEqualTo(120);
        assertThat(wastedTokens("completion")).isEqualTo(45);
    }

    @Test
    void retriesWithFormatDiagnosticOnFencedAndPlainParseFailure() {
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                observer.accept(new StructuredAttemptFailure("```json\n{\"subtasks\":[", true, 80, 15));
                throw new AiMalformedOutputException("parse failed");
            }
            return new AiStructuredCompletion<>(validator.apply(valid), "gpt-test", 150, 50);
        });

        service.propose(userId, workspaceId, "Add audit log");

        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(eq(AiFeature.TASK_BREAKDOWN), anyString(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(userCaptor.getAllValues().get(1))
                .contains("[HARD] format:", "markdown code fences");
        assertThat(repairRetries("invalid_json")).isEqualTo(1);
        assertThat(wastedTokens("prompt")).isEqualTo(80);
        assertThat(wastedTokens("completion")).isEqualTo(15);

        // Plain unparseable output without fences.
        AiChatGateway plainGateway = mock(AiChatGateway.class);
        TaskBreakdownService plainService = new TaskBreakdownService(
                plainGateway, rateLimiter, membership, properties, new LogSanitizer(properties), metrics,
                boardApiProvider);
        AtomicInteger counter = new AtomicInteger();
        when(plainGateway.completeEntity(eq(AiFeature.TASK_BREAKDOWN), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any()))
                .thenAnswer(inv -> {
                    int attempt = counter.incrementAndGet();
                    @SuppressWarnings("unchecked")
                    Consumer<StructuredAttemptFailure> observer = inv.getArgument(7);
                    if (attempt == 1) {
                        observer.accept(new StructuredAttemptFailure("not json", true, 10, 5));
                        throw new AiMalformedOutputException("parse failed");
                    }
                    return new AiStructuredCompletion<>(valid, "gpt-test", 20, 10);
                });

        plainService.propose(userId, workspaceId, "Add audit log");
        ArgumentCaptor<String> plainUser = ArgumentCaptor.forClass(String.class);
        verify(plainGateway, times(2)).completeEntity(eq(AiFeature.TASK_BREAKDOWN), anyString(), plainUser.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(plainUser.getAllValues().get(1))
                .contains("[HARD] format: Output was not valid RFC8259 JSON matching the required schema");
        assertThat(repairRetries("invalid_json")).isEqualTo(2);
    }

    @Test
    void throwsOutputInvalidAndRecordsWastedTokensForAllFailedAttempts() {
        stubGateway((attempt, validator, observer) -> {
            observer.accept(new StructuredAttemptFailure("bad-" + attempt, true, 50 * attempt, 10 * attempt));
            throw new AiMalformedOutputException("parse failed");
        });

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add webhooks"))
                .isInstanceOf(AiApiException.class)
                .satisfies(ex -> {
                    AiApiException apiEx = (AiApiException) ex;
                    assertThat(apiEx.status()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(apiEx.code()).isEqualTo("AI_OUTPUT_INVALID");
                });

        assertThat(repairRetries("invalid_json")).isEqualTo(1);
        assertThat(wastedTokens("prompt")).isEqualTo(150);
        assertThat(wastedTokens("completion")).isEqualTo(30);
    }

    @Test
    void doesNotRetryWhenMaxOutputAttemptsIsOne() {
        properties.getBreakdown().setMaxOutputAttempts(1);
        stubGateway((attempt, validator, observer) -> {
            observer.accept(new StructuredAttemptFailure("bad", true, 60, 12));
            throw new AiMalformedOutputException("parse failed");
        });

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add webhooks"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).code())
                .isEqualTo("AI_OUTPUT_INVALID");

        verify(gateway, times(1)).completeEntity(any(), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(repairRetries("invalid_json")).isZero();
        assertThat(repairRetries("validation_failed")).isZero();
        assertThat(wastedTokens("prompt")).isEqualTo(60);
        assertThat(wastedTokens("completion")).isEqualTo(12);
    }

    @Test
    void doesNotRetryPromptRejectedOrProviderUnavailable() {
        when(gateway.completeEntity(any(), anyString(), anyString(), eq(TaskBreakdownProposal.class),
                anyInt(), nullable(Double.class), any(), any()))
                .thenThrow(new AiPromptRejectedException("AI_PROMPT_TOO_LARGE", "too large"));

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add webhooks"))
                .isInstanceOf(AiPromptRejectedException.class);
        verify(gateway, times(1)).completeEntity(any(), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());

        when(gateway.completeEntity(any(), anyString(), anyString(), eq(TaskBreakdownProposal.class),
                anyInt(), nullable(Double.class), any(), any()))
                .thenThrow(new AiProviderUnavailableException(30, new RuntimeException("down")));

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add webhooks"))
                .isInstanceOf(AiProviderUnavailableException.class);
        verify(gateway, times(2)).completeEntity(any(), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(repairRetries("validation_failed")).isZero();
        assertThat(repairRetries("invalid_json")).isZero();
    }

    @Test
    void loadsBacklogContextAfterSecurityChecksAndOmitsOnRepair() {
        properties.getBreakdown().setBacklogContextEnabled(true);
        properties.getBreakdown().setBacklogContextMaxTasks(2);
        when(boardApiProvider.getIfAvailable()).thenReturn(boardApi);
        when(boardApi.findTasksByProject(workspaceId)).thenReturn(List.of(
                taskSummary("  Existing\n<b>one</b>  "),
                taskSummary("   "),
                taskSummary("Existing two"),
                taskSummary("Existing three")));
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                observer.accept(new StructuredAttemptFailure("bad", true, 20, 5));
                throw new AiMalformedOutputException("parse failed");
            }
            return new AiStructuredCompletion<>(valid, "gpt-test", 30, 10);
        });

        assertThat(service.propose(userId, workspaceId, "Add reports")).isEqualTo(valid);

        InOrder order = inOrder(rateLimiter, membership, boardApi, gateway);
        order.verify(rateLimiter).check(userId, AiFeature.TASK_BREAKDOWN.tag());
        order.verify(membership).requireMember(userId, workspaceId);
        order.verify(boardApi).findTasksByProject(workspaceId);
        order.verify(gateway, times(2)).completeEntity(any(), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());

        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(any(), systemCaptor.capture(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());

        assertThat(systemCaptor.getAllValues().get(0)).contains("BEGIN EXISTING TASKS <id>");
        String attempt1User = userCaptor.getAllValues().get(0);
        Matcher existingId = Pattern.compile("BEGIN EXISTING TASKS ([0-9a-f]{24})").matcher(attempt1User);
        Matcher reqId = Pattern.compile("BEGIN REQUIREMENT ([0-9a-f]{24})").matcher(attempt1User);
        assertThat(existingId.find()).isTrue();
        assertThat(reqId.find()).isTrue();
        assertThat(existingId.group(1)).isEqualTo(reqId.group(1));
        assertThat(attempt1User)
                .contains("- Existing one", "- Existing two")
                .doesNotContain("Existing three", "<b>");

        assertThat(systemCaptor.getAllValues().get(1)).doesNotContain("BEGIN EXISTING TASKS <id>");
        assertThat(userCaptor.getAllValues().get(1)).doesNotContain("BEGIN EXISTING TASKS", "Existing one");
    }

    @Test
    void skipsBacklogReadWhenSecurityChecksReject() {
        properties.getBreakdown().setBacklogContextEnabled(true);

        assertThatThrownBy(() -> service.propose(null, workspaceId, "Add reports"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThatThrownBy(() -> service.propose(userId, null, "Add reports"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service.propose(userId, workspaceId, "   "))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.BAD_REQUEST);

        doThrow(AiApiException.forbidden()).when(membership).requireMember(userId, workspaceId);
        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add reports"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.FORBIDDEN);

        doThrow(AiApiException.rateLimited(10)).when(rateLimiter).check(userId, AiFeature.TASK_BREAKDOWN.tag());
        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add reports"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        verifyNoInteractions(boardApiProvider, boardApi, gateway);
    }

    @Test
    void failsOpenWhenBoardApiThrowsOrIsAbsent() {
        properties.getBreakdown().setBacklogContextEnabled(true);
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> new AiStructuredCompletion<>(valid, "gpt-test", 10, 5));

        when(boardApiProvider.getIfAvailable()).thenReturn(boardApi);
        when(boardApi.findTasksByProject(workspaceId)).thenThrow(new RuntimeException("board unavailable"));
        assertThat(service.propose(userId, workspaceId, "Add reports")).isEqualTo(valid);

        when(boardApiProvider.getIfAvailable()).thenReturn(null);
        assertThat(service.propose(userId, workspaceId, "Add reports")).isEqualTo(valid);

        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(any(), anyString(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(userCaptor.getAllValues()).allSatisfy(u -> assertThat(u).doesNotContain("BEGIN EXISTING TASKS"));
    }

    @Test
    void includesFewShotOnlyOnFirstAttemptWhenEnabled() {
        properties.getBreakdown().setFewShotEnabled(true);
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                observer.accept(new StructuredAttemptFailure("bad", true, 20, 5));
                throw new AiMalformedOutputException("parse failed");
            }
            return new AiStructuredCompletion<>(valid, "gpt-test", 30, 10);
        });

        service.propose(userId, workspaceId, "Add reports");

        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(any(), anyString(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(userCaptor.getAllValues().get(0)).contains("Example 1 output:", "Example 2 output:");
        assertThat(userCaptor.getAllValues().get(1)).doesNotContain("Example 1 output:", "Example 2 output:");
    }

    @Test
    void clipsRepairDraftForLegacyFormatOverheadAtDefaultPromptLimit() {
        int formatOverhead = AiChatGateway.structuredFormatOverheadChars(TaskBreakdownProposal.class);
        when(gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class)).thenReturn(false);
        String requirement = "r".repeat(4_000);
        String oversizedDraft = "d".repeat(StructuredAttemptFailure.MAX_RAW_TEXT_CHARS);
        TaskBreakdownProposal invalid = new TaskBreakdownProposal(
                Collections.nCopies(5, new ProposedTask("   ", "", List.of())));
        TaskBreakdownProposal valid = validProposal(3);

        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                try {
                    validator.apply(invalid);
                } catch (AiMalformedOutputException ex) {
                    assertThat(ex.getMessage()).endsWith("; (+3 more)");
                    observer.accept(new StructuredAttemptFailure(oversizedDraft, false, 150, 90));
                    throw ex;
                }
            }
            return new AiStructuredCompletion<>(validator.apply(valid), "gpt-test", 200, 60);
        });

        assertThat(service.propose(userId, workspaceId, requirement)).isEqualTo(valid);

        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(eq(AiFeature.TASK_BREAKDOWN), systemCaptor.capture(),
                userCaptor.capture(), eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        String repairSystem = systemCaptor.getAllValues().get(1);
        String repairUser = userCaptor.getAllValues().get(1);
        assertThat(repairSystem.length() + repairUser.length() + formatOverhead).isLessThanOrEqualTo(16_000);

        Matcher reqMatcher = Pattern.compile("BEGIN REQUIREMENT ([0-9a-f]{24})\\n(.*?)\\nEND REQUIREMENT \\1",
                Pattern.DOTALL).matcher(repairUser);
        Matcher draftMatcher = Pattern.compile("BEGIN PREVIOUS DRAFT ([0-9a-f]{24})\\n(.*?)\\nEND PREVIOUS DRAFT \\1",
                Pattern.DOTALL).matcher(repairUser);
        assertThat(reqMatcher.find()).isTrue();
        assertThat(draftMatcher.find()).isTrue();
        assertThat(draftMatcher.group(1)).isEqualTo(reqMatcher.group(1));
        assertThat(reqMatcher.group(2)).hasSize(4_000);
        assertThat(draftMatcher.group(2).length()).isLessThan(oversizedDraft.length());
    }

    @Test
    void omitsFewShotWhenLegacyFormatOverheadWouldOverflowBudget() {
        int formatOverhead = AiChatGateway.structuredFormatOverheadChars(TaskBreakdownProposal.class);
        String requirement = "r".repeat(4_000);
        int withFewShot = TaskBreakdownPrompts.SYSTEM.length()
                + TaskBreakdownPrompts.user(requirement, List.of(), true, 16_000).length();
        // Fits on native mode, overflows on legacy mode once formatOverhead is reserved.
        int budget = withFewShot + formatOverhead - 50;
        properties.getChat().setMaxPromptChars(budget);
        properties.getBreakdown().setFewShotEnabled(true);
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> new AiStructuredCompletion<>(valid, "gpt-test", 10, 5));

        when(gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class)).thenReturn(false);
        service.propose(userId, workspaceId, requirement);

        when(gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class)).thenReturn(true);
        service.propose(userId, workspaceId, requirement);

        ArgumentCaptor<String> systemCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(eq(AiFeature.TASK_BREAKDOWN), systemCaptor.capture(),
                userCaptor.capture(), eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        String legacySystem = systemCaptor.getAllValues().get(0);
        String legacyUser = userCaptor.getAllValues().get(0);
        assertThat(legacyUser).doesNotContain("Example 1 output:");
        assertThat(legacySystem.length() + legacyUser.length() + formatOverhead).isLessThanOrEqualTo(budget);
        assertThat(userCaptor.getAllValues().get(1)).contains("Example 1 output:", "Example 2 output:");
    }

    @Test
    void skipsRepairRetryAndReturns502WhenMinimalRepairExceedsBudget() {
        properties.getChat().setMaxPromptChars(5_500);
        when(gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class)).thenReturn(true);
        stubGateway((attempt, validator, observer) -> {
            observer.accept(new StructuredAttemptFailure("bad", true, 50, 10));
            throw new AiMalformedOutputException("parse failed");
        });

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "r".repeat(4_000)))
                .isInstanceOf(AiApiException.class)
                .satisfies(ex -> {
                    AiApiException apiEx = (AiApiException) ex;
                    assertThat(apiEx.status()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(apiEx.code()).isEqualTo("AI_OUTPUT_INVALID");
                });

        verify(gateway, times(1)).completeEntity(any(), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        assertThat(repairRetries("invalid_json")).isZero();
        assertThat(repairRetries("validation_failed")).isZero();
        assertThat(wastedTokens("prompt")).isEqualTo(50);
        assertThat(wastedTokens("completion")).isEqualTo(10);
    }

    @Test
    void convertsAttemptTwoPromptRejectedTo502() {
        properties.getBreakdown().setMaxOutputAttempts(3);
        when(gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class)).thenReturn(true);
        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                observer.accept(new StructuredAttemptFailure("bad", true, 40, 8));
                throw new AiMalformedOutputException("parse failed");
            }
            throw new AiPromptRejectedException("AI_PROMPT_TOO_LARGE", "too large");
        });

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add webhooks"))
                .isInstanceOf(AiApiException.class)
                .satisfies(ex -> {
                    AiApiException apiEx = (AiApiException) ex;
                    assertThat(apiEx.status()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(apiEx.code()).isEqualTo("AI_OUTPUT_INVALID");
                });

        verify(gateway, times(2)).completeEntity(any(), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
    }

    @Test
    void stripsAnsiControlBidiAndUnicodeTagCharsFromRepairDraftWhilePreservingJson() {
        String secret = "sk-1234567890abcdefghijklmnop";
        String longToken = "k".repeat(300);
        String rawDraft = "{\n\t\"title\": \"\u001B[31mRed\u001B[0m\u001B]0;osc\u0007\u001B]2;st\u001B\\"
                + "\r\0\u202E" + secret + "\uDB40\uDC41\",\n\t\"long\": \"" + longToken + "\",\n\t\"items\": [1, 2]\n}";
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                observer.accept(new StructuredAttemptFailure(rawDraft, true, 30, 10));
                throw new AiMalformedOutputException("parse failed");
            }
            return new AiStructuredCompletion<>(valid, "gpt-test", 40, 12);
        });

        service.propose(userId, workspaceId, "Add reports");

        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        verify(gateway, times(2)).completeEntity(any(), anyString(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any());
        Matcher draftMatcher = Pattern.compile("BEGIN PREVIOUS DRAFT ([0-9a-f]{24})\\n(.*?)\\nEND PREVIOUS DRAFT \\1",
                Pattern.DOTALL).matcher(userCaptor.getAllValues().get(1));
        assertThat(draftMatcher.find()).isTrue();
        assertThat(draftMatcher.group(2)).isEqualTo(
                "{\n\t\"title\": \"Red[REDACTED]\",\n\t\"long\": \"" + longToken + "\",\n\t\"items\": [1, 2]\n}");
    }

    @Test
    void retriesUpToThreeAttemptsWithFreshDiagnosticsAndRepairTemperature() {
        properties.getBreakdown().setMaxOutputAttempts(3);
        TaskBreakdownProposal invalid = validProposal(2);
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) -> {
            if (attempt == 1) {
                observer.accept(new StructuredAttemptFailure("not-json", true, 10, 2));
                throw new AiMalformedOutputException("parse failed");
            }
            if (attempt == 2) {
                try {
                    validator.apply(invalid);
                } catch (AiMalformedOutputException ex) {
                    observer.accept(new StructuredAttemptFailure("{\"subtasks\":[{},{}]}", false, 20, 4));
                    throw ex;
                }
            }
            return new AiStructuredCompletion<>(validator.apply(valid), "gpt-test", 30, 6);
        });

        assertThat(service.propose(userId, workspaceId, "Add reports")).isEqualTo(valid);

        ArgumentCaptor<String> userCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Double> tempCaptor = ArgumentCaptor.forClass(Double.class);
        verify(gateway, times(3)).completeEntity(any(), anyString(), userCaptor.capture(),
                eq(TaskBreakdownProposal.class), anyInt(), tempCaptor.capture(), any(), any());
        assertThat(tempCaptor.getAllValues()).containsExactly(null, 0.0, 0.0);
        assertThat(userCaptor.getAllValues().get(1)).contains("[HARD] format:");
        assertThat(userCaptor.getAllValues().get(2))
                .contains("[HARD] subtasks:")
                .doesNotContain("[HARD] format:", "not-json");
        assertThat(repairRetries("invalid_json")).isEqualTo(1);
        assertThat(repairRetries("validation_failed")).isEqualTo(1);
        assertThat(wastedTokens("prompt")).isEqualTo(30);
        assertThat(wastedTokens("completion")).isEqualTo(6);
    }

    @Test
    void proposeVerifiedMemberSkipsMembershipWhileEnforcingAuthValidationAndRateLimit() {
        TaskBreakdownProposal valid = validProposal(3);
        stubGateway((attempt, validator, observer) ->
                new AiStructuredCompletion<>(validator.apply(valid), "gpt-test", 40, 20));
        doThrow(AiApiException.forbidden()).when(membership).requireMember(userId, workspaceId);

        assertThat(service.proposeVerifiedMember(userId, workspaceId, "Add CSV export")).isEqualTo(valid);
        verify(rateLimiter).check(userId, AiFeature.TASK_BREAKDOWN.tag());
        verifyNoInteractions(membership);

        assertThatThrownBy(() -> service.propose(userId, workspaceId, "Add CSV export"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.FORBIDDEN);
        verify(membership).requireMember(userId, workspaceId);

        assertThatThrownBy(() -> service.proposeVerifiedMember(null, workspaceId, "Add CSV export"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThatThrownBy(() -> service.proposeVerifiedMember(userId, null, "Add CSV export"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service.proposeVerifiedMember(userId, workspaceId, "   "))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service.proposeVerifiedMember(
                userId, workspaceId, "a".repeat(TaskBreakdownRequest.MAX_DESCRIPTION_LENGTH + 1)))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.BAD_REQUEST);

        doThrow(AiApiException.rateLimited(15)).when(rateLimiter).check(userId, AiFeature.TASK_BREAKDOWN.tag());
        assertThatThrownBy(() -> service.proposeVerifiedMember(userId, workspaceId, "Add CSV export"))
                .isInstanceOf(AiApiException.class)
                .extracting(ex -> ((AiApiException) ex).status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void stripsEchoedDatamarkersFromAcceptedProposalWhilePreservingExpressions() {
        TaskBreakdownProposal echoed = new TaskBreakdownProposal(List.of(
                new ProposedTask("Implement^OAuth^login",
                        "Configure^callback^URL with 2^3 retries and x^2 backoff.",
                        List.of("Add^PKCE^support", "Validate ^[A-Z] pattern")),
                new ProposedTask("Thiết^kế^CSDL",
                        "Lưu^phiên^đăng^nhập cho^người^dùng.",
                        List.of("Tạo^bảng^token")),
                new ProposedTask("Add^unit^tests",
                        "Cover^success^and^error^flows.",
                        List.of("Verify^state^parameter"))));
        stubGateway((attempt, validator, observer) ->
                new AiStructuredCompletion<>(validator.apply(echoed), "gpt-test", 50, 25));

        TaskBreakdownProposal result = service.proposeVerifiedMember(userId, workspaceId, "Add OAuth login");

        assertThat(result.subtasks()).containsExactly(
                new ProposedTask("Implement OAuth login",
                        "Configure callback URL with 2^3 retries and x^2 backoff.",
                        List.of("Add PKCE support", "Validate ^[A-Z] pattern")),
                new ProposedTask("Thiết kế CSDL",
                        "Lưu phiên đăng nhập cho người dùng.",
                        List.of("Tạo bảng token")),
                new ProposedTask("Add unit tests",
                        "Cover success and error flows.",
                        List.of("Verify state parameter")));
    }

    @FunctionalInterface
    private interface GatewayHandler {
        AiStructuredCompletion<TaskBreakdownProposal> handle(
                int attempt,
                UnaryOperator<TaskBreakdownProposal> validator,
                Consumer<StructuredAttemptFailure> observer);
    }

    @SuppressWarnings("unchecked")
    private void stubGateway(GatewayHandler handler) {
        AtomicInteger counter = new AtomicInteger();
        when(gateway.completeEntity(eq(AiFeature.TASK_BREAKDOWN), anyString(), anyString(),
                eq(TaskBreakdownProposal.class), anyInt(), nullable(Double.class), any(), any()))
                .thenAnswer(inv -> handler.handle(
                        counter.incrementAndGet(),
                        (UnaryOperator<TaskBreakdownProposal>) inv.getArgument(6),
                        (Consumer<StructuredAttemptFailure>) inv.getArgument(7)));
    }

    private TaskSummary taskSummary(String title) {
        return new TaskSummary(UUID.randomUUID(), workspaceId, title, "TODO", null, null);
    }

    private static TaskBreakdownProposal validProposal(int count) {
        return new TaskBreakdownProposal(IntStream.rangeClosed(1, count)
                .mapToObj(i -> new ProposedTask("Subtask " + i, "Do part " + i + ".", List.of("Step a", "Step b")))
                .toList());
    }

    private double repairRetries(String reason) {
        var counter = registry.find("devflow.ai.breakdown.repair_retries").tag("reason", reason).counter();
        return counter == null ? 0.0 : counter.count();
    }

    private double wastedTokens(String type) {
        var counter = registry.find("devflow.ai.breakdown.wasted_tokens").tag("type", type).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
