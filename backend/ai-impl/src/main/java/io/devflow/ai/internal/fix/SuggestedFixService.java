package io.devflow.ai.internal.fix;

import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.api.DraftPrSuggestion;
import io.devflow.ai.api.SuggestedFix;
import io.devflow.ai.api.SuggestedFixConfidence;
import io.devflow.ai.api.SuggestedFixRequest;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver.ResolvedTaskCiSummary;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Proposes a structured, reviewable remediation for one failed CI attempt (T-060 D3). Read-only toward the board: it
 * never writes a task, a checklist item or an AI row, never applies the diff and never executes a step.
 *
 * <p>Order of checks (design D4): caller (401) — {@link #suggest} also rejects a missing task id (400) — per-user AI
 * rate limit (429), task context (404 {@code TASK_NOT_FOUND}, 503 when Board cannot be read), workspace membership
 * (403, or a fail-closed 503), then the shared O2 resolver (404 when nothing summarized is linked, 503 when GitCI
 * cannot be read), then the model. So a foreign workspace, an unknown task, an unlinked or unsummarized attempt and an
 * exhausted budget all cost zero model calls.
 *
 * <p>The workspace always comes from {@link BoardApi#findTaskContext}, never from request data (O4). An archived board
 * still gets a suggestion: the failure stays readable after the card is archived. An answer that is malformed or
 * outside the caps is asked for again up to {@code devflow.ai.suggested-fix.max-output-attempts} times in total, then
 * fails with 502 and no partial remediation.
 *
 * <p>Logs carry ids, the feature and counts only — never prompts, keys, CI summary text or model output.
 */
@Service
public class SuggestedFixService {

    private static final Logger log = LoggerFactory.getLogger(SuggestedFixService.class);

    private static final String RESULT_SUCCESS = "success";
    private static final String RESULT_RATE_LIMITED = "rate_limited";
    private static final String RESULT_TASK_NOT_FOUND = "task_not_found";
    private static final String RESULT_FORBIDDEN = "forbidden";
    private static final String RESULT_SUMMARY_NOT_FOUND = "summary_not_found";
    private static final String RESULT_INVALID_OUTPUT = "invalid_output";
    private static final String RESULT_PROVIDER_UNAVAILABLE = "provider_unavailable";
    private static final String RESULT_ERROR = "error";

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final BoardApi boardApi;
    private final TaskCiSummaryResolver resolver;
    private final AiProperties properties;
    private final MeterRegistry registry;

    @Autowired
    public SuggestedFixService(AiChatGateway gateway, AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership, BoardApi boardApi, TaskCiSummaryResolver resolver,
            AiProperties properties, ObjectProvider<MeterRegistry> registryProvider) {
        this(gateway, rateLimiter, membership, boardApi, resolver, properties,
                registryProvider.getIfAvailable(SimpleMeterRegistry::new));
    }

    /** Test seam: the same service over an explicit registry, so a slice test can assert on the bounded counter. */
    SuggestedFixService(AiChatGateway gateway, AiRateLimiter rateLimiter, WorkspaceMembershipChecker membership,
            BoardApi boardApi, TaskCiSummaryResolver resolver, AiProperties properties, MeterRegistry registry) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.boardApi = boardApi;
        this.resolver = resolver;
        this.properties = properties;
        this.registry = registry;
    }

    /**
     * @param userId  the authenticated caller; must be a member of the task's workspace
     * @param taskId  DevFlow task whose failure is remediated
     * @param request optional explicit {@code pipelineId}; null or blank means the newest linked failed attempt
     * @throws AiApiException 400/401/403/404/429/502/503 as documented on the class
     */
    public SuggestedFix suggest(UUID userId, UUID taskId, SuggestedFixRequest request) {
        GeneratedFix generated = generate(userId, taskId, request == null ? null : request.pipelineId(), false);
        TaskFailedCiAttempt attempt = generated.attempt();
        SuggestedFixDraft draft = generated.draft();
        return new SuggestedFix(generated.workspaceId(), taskId, attempt.pipelineId().toString(),
                attempt.providerRunId(), attempt.runAttempt(), draft.summary(), draft.steps(), draft.diff(),
                SuggestedFixConfidence.valueOf(draft.confidence()), draft.caveats());
    }

    public DraftPrSuggestion suggestDraftPr(UUID userId, UUID taskId, UUID pipelineId) {
        if (pipelineId == null) {
            throw AiApiException.badRequest("PIPELINE_REQUIRED", "pipelineId is required.");
        }
        GeneratedFix generated = generate(userId, taskId, pipelineId.toString(), true);
        TaskFailedCiAttempt attempt = generated.attempt();
        return new DraftPrSuggestion(generated.workspaceId(), taskId, attempt.pipelineId().toString(),
                attempt.providerRunId(), attempt.runAttempt(), generated.draft().diff());
    }

    private GeneratedFix generate(UUID userId, UUID taskId, String pipelineId, boolean draftPr) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (taskId == null) {
            throw AiApiException.badRequest("TASK_REQUIRED", "taskId is required.");
        }
        String result = RESULT_ERROR;
        try {
            rateLimiter.check(userId, AiFeature.SUGGESTED_FIX.tag());

            TaskContext context = taskContext(taskId);
            membership.requireMember(userId, context.workspaceId());
            ResolvedTaskCiSummary resolved = resolver.resolveForAuthorizedWorkspace(context.workspaceId(), taskId,
                    pipelineId);
            SuggestedFixDraft draft = remediate(userId, taskId, context.workspaceId(), resolved, draftPr);
            result = RESULT_SUCCESS;
            return new GeneratedFix(context.workspaceId(), resolved.attempt(), draft);
        } catch (AiApiException failure) {
            result = switch (failure.code()) {
                case "AI_RATE_LIMITED" -> RESULT_RATE_LIMITED;
                case "TASK_NOT_FOUND" -> RESULT_TASK_NOT_FOUND;
                case "WORKSPACE_ACCESS_DENIED" -> RESULT_FORBIDDEN;
                case "CI_SUMMARY_NOT_FOUND" -> RESULT_SUMMARY_NOT_FOUND;
                case "AI_OUTPUT_INVALID" -> RESULT_INVALID_OUTPUT;
                default -> RESULT_ERROR;
            };
            throw failure;
        } catch (AiProviderUnavailableException unavailable) {
            result = RESULT_PROVIDER_UNAVAILABLE;
            throw unavailable;
        } finally {
            registry.counter("devflow.ai.suggested_fix", "result", result).increment();
        }
    }

    private SuggestedFixDraft remediate(UUID userId, UUID taskId, UUID workspaceId,
            ResolvedTaskCiSummary resolved, boolean draftPr) {
        TaskFailedCiAttempt attempt = resolved.attempt();
        CiFailureSummary summary = resolved.summary();
        TaskSummary task = taskOf(taskId);
        String userPrompt = SuggestedFixPrompts.user(
                task == null ? null : task.title(),
                task == null ? null : task.status(),
                summary.repo(), summary.commitSha(), summary.providerRunId(), summary.runAttempt(),
                summary.summaryMarkdown());

        AiProperties.SuggestedFix policy = properties.getSuggestedFix();
        int attempts = policy.getMaxOutputAttempts();
        String systemPrompt = draftPr ? SuggestedFixPrompts.DRAFT_PR_SYSTEM : SuggestedFixPrompts.SYSTEM;
        int maxTokens = draftPr ? properties.draftPrMaxOutputTokens() : policy.getMaxOutputTokens();
        for (int attemptNumber = 1; attemptNumber <= attempts; attemptNumber++) {
            try {
                AiStructuredCompletion<SuggestedFixDraft> completion = gateway.completeEntity(
                        AiFeature.SUGGESTED_FIX, systemPrompt, userPrompt, SuggestedFixDraft.class, maxTokens,
                        draftPr ? SuggestedFixValidator::normalizeForDraftPr : SuggestedFixValidator::normalize);
                SuggestedFixDraft draft = completion.entity();
                log.info("Suggested fix proposed userId={} workspaceId={} taskId={} pipelineId={} steps={} "
                                + "diffChars={} caveats={} attempt={} model={}",
                        userId, workspaceId, taskId, attempt.pipelineId(), draft.steps().size(),
                        draft.diff() == null ? 0 : draft.diff().length(), draft.caveats().size(), attemptNumber,
                        completion.model());
                return draft;
            } catch (AiMalformedOutputException malformed) {
                log.warn("Suggested fix answer unusable userId={} workspaceId={} taskId={} attempt={}/{} reason={}",
                        userId, workspaceId, taskId, attemptNumber, attempts, malformed.getMessage());
            }
        }
        throw AiApiException.outputInvalid();
    }

    private record GeneratedFix(UUID workspaceId, TaskFailedCiAttempt attempt, SuggestedFixDraft draft) {}

    /**
     * Reads the task's current scope. An unreadable Board is a 503, never a 404: an outage must not look like a task
     * that does not exist.
     */
    private TaskContext taskContext(UUID taskId) {
        Optional<TaskContext> context;
        try {
            context = boardApi.findTaskContext(taskId);
        } catch (RuntimeException failure) {
            log.error("Task context could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        return context.orElseThrow(() -> AiApiException.notFound("TASK_NOT_FOUND",
                "No task with this id exists."));
    }

    /** Optional grounding only: losing the title must not fail a remediation that already has the summary. */
    private TaskSummary taskOf(UUID taskId) {
        try {
            return boardApi.findTask(taskId).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Task details could not be read for grounding taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            return null;
        }
    }
}
