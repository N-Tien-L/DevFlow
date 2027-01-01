package io.devflow.ai.internal.fix;

import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.api.AiChecklistRequest;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver.ResolvedTaskCiSummary;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.qa.PreviousTurns;
import io.devflow.ai.internal.outcome.AnswerOutcomes;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.taskhelp.TaskHelpCalls;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Proposes a reviewable checklist for a task (T-060 D2). The AI module has no write path to Board: this service only
 * returns items, and the user persists the confirmed ones through the existing Board endpoint
 * {@code POST /api/v1/tasks/{taskId}/checklist-items}.
 *
 * <p>Order of checks: caller (401) — {@link #propose} also rejects a missing task id (400) — lookup limit, task context
 * (404 {@code TASK_NOT_FOUND}, 503 when Board cannot be read), workspace membership (403, or a fail-closed 503),
 * archived task (409 {@code TASK_ARCHIVED}), for the assistant a task with only a title (409
 * {@code AI_CHECKLIST_NEEDS_DETAIL}), per-user AI rate limit (429), optional CI grounding, then the model. A refused
 * request costs no AI turn.
 *
 * <p>The workspace always comes from {@link BoardApi#findTaskContext}, never from request data (O4). An answer outside
 * the checklist caps is asked for again up to {@code devflow.ai.ai-checklist.max-output-attempts} times in total, then
 * fails with 502 and no partial proposal. With {@code devflow.ai.task-help.enabled} the model also sees what the task
 * already says, and items that repeat the existing checklist are dropped. Logs carry ids and counts only — never
 * prompts, keys or model output.
 */
@Service
public class AiChecklistService {

    private static final Logger log = LoggerFactory.getLogger(AiChecklistService.class);

    private static final int MAX_COMMENTS = 8;

    private static final String RESULT_SUCCESS = "success";
    private static final String RESULT_RATE_LIMITED = "rate_limited";
    private static final String RESULT_TASK_NOT_FOUND = "task_not_found";
    private static final String RESULT_FORBIDDEN = "forbidden";
    private static final String RESULT_TASK_ARCHIVED = "task_archived";
    private static final String RESULT_INVALID_OUTPUT = "invalid_output";
    private static final String RESULT_PROVIDER_UNAVAILABLE = "provider_unavailable";
    private static final String RESULT_ERROR = "error";

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final BoardApi boardApi;
    private final TaskCiSummaryResolver resolver;
    private final AiProperties properties;
    private final AnswerOutcomes outcomes;
    private final LogSanitizer secrets;
    private final TaskHelpCalls lookups;
    private final MeterRegistry registry;

    @Autowired
    public AiChecklistService(AiChatGateway gateway, AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership, BoardApi boardApi, TaskCiSummaryResolver resolver,
            AiProperties properties, AnswerOutcomes outcomes, LogSanitizer secrets, TaskHelpCalls lookups,
            ObjectProvider<MeterRegistry> registryProvider) {
        this(gateway, rateLimiter, membership, boardApi, resolver, properties, outcomes, secrets, lookups,
                registryProvider.getIfAvailable(SimpleMeterRegistry::new));
    }

    /** Test seam: the same service over an explicit registry, so a slice test can assert on the bounded counter. */
    AiChecklistService(AiChatGateway gateway, AiRateLimiter rateLimiter, WorkspaceMembershipChecker membership,
            BoardApi boardApi, TaskCiSummaryResolver resolver, AiProperties properties,
            AnswerOutcomes outcomes, LogSanitizer secrets, TaskHelpCalls lookups, MeterRegistry registry) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.boardApi = boardApi;
        this.resolver = resolver;
        this.properties = properties;
        this.outcomes = outcomes;
        this.secrets = secrets;
        this.lookups = lookups;
        this.registry = registry;
    }

    /**
     * @param userId  the authenticated caller; must be a member of the task's workspace
     * @param taskId  DevFlow task the checklist is proposed for
     * @param request optional explicit {@code pipelineId} used to ground the proposal on one linked failed attempt
     * @throws AiApiException 400/401/403/404/409/429/502/503 as documented on the class
     */
    public AiChecklistProposal propose(UUID userId, UUID taskId, AiChecklistRequest request) {
        return propose(userId, taskId, request, "");
    }

    /** {@code conversation} holds rendered earlier turns, for the assistant. Empty leaves the prompt as it is. */
    public AiChecklistProposal propose(UUID userId, UUID taskId, AiChecklistRequest request, String conversation) {
        return propose(userId, taskId, request, conversation, false);
    }

    /** With {@code askForDetail} a task that holds nothing but a title is asked about instead of guessed. */
    public AiChecklistProposal propose(UUID userId, UUID taskId, AiChecklistRequest request, String conversation,
            boolean askForDetail) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (taskId == null) {
            throw AiApiException.badRequest("TASK_REQUIRED", "taskId is required.");
        }
        String result = RESULT_ERROR;
        try {
            lookups.lookup(userId);
            TaskContext context = taskContext(taskId);
            membership.requireMember(userId, context.workspaceId());
            if (!context.active()) {
                throw AiApiException.conflict("TASK_ARCHIVED",
                        "This task is archived, so no checklist can be proposed for it.");
            }
            if (askForDetail && titleOnly(context.workspaceId(), taskId)) {
                throw AiApiException.conflict("AI_CHECKLIST_NEEDS_DETAIL",
                        "This task has only a title. Add a description, or go on with the title.");
            }
            rateLimiter.check(userId, AiFeature.AI_CHECKLIST.tag());
            AiChecklistProposal proposal = propose(userId, taskId, context.workspaceId(), optionalSummary(
                    context.workspaceId(), taskId, request), request == null ? null : request.language(),
                    conversation);
            result = RESULT_SUCCESS;
            return proposal;
        } catch (AiApiException failure) {
            result = switch (failure.code()) {
                case "AI_RATE_LIMITED" -> RESULT_RATE_LIMITED;
                case "TASK_NOT_FOUND" -> RESULT_TASK_NOT_FOUND;
                case "WORKSPACE_ACCESS_DENIED" -> RESULT_FORBIDDEN;
                case "TASK_ARCHIVED" -> RESULT_TASK_ARCHIVED;
                case "AI_CHECKLIST_COMPLETE" -> "complete";
                case "AI_CHECKLIST_NEEDS_DETAIL" -> "needs_detail";
                case "AI_OUTPUT_INVALID" -> RESULT_INVALID_OUTPUT;
                default -> RESULT_ERROR;
            };
            throw failure;
        } catch (AiProviderUnavailableException unavailable) {
            result = RESULT_PROVIDER_UNAVAILABLE;
            throw unavailable;
        } finally {
            registry.counter("devflow.ai.checklist_proposal", "result", result).increment();
        }
    }

    /** What cannot be read is not empty. An unreadable CI store ends the request, as it does for the proposal. */
    private boolean titleOnly(UUID workspaceId, UUID taskId) {
        TaskCommentThread thread = threadOf(workspaceId, taskId);
        if (thread == null || thread.description() != null && !thread.description().isBlank()
                || thread.totalCommentCount() > 0 || !thread.comments().isEmpty()) {
            return false;
        }
        try {
            if (!boardApi.findTaskChecklist(workspaceId, taskId).isEmpty()) {
                return false;
            }
        } catch (RuntimeException failure) {
            log.warn("Checklist could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            return false;
        }
        return resolver.findLatestAttempt(workspaceId, taskId).isEmpty();
    }

    private Optional<ResolvedTaskCiSummary> optionalSummary(UUID workspaceId, UUID taskId,
            AiChecklistRequest request) {
        return resolver.findOptionalSummaryForAuthorizedWorkspace(workspaceId, taskId,
                request == null ? null : request.pipelineId());
    }

    private AiChecklistProposal propose(UUID userId, UUID taskId, UUID workspaceId,
            Optional<ResolvedTaskCiSummary> ciContext, String language, String conversation) {
        TaskSummary task = taskOf(taskId);
        String storedSummary = ciContext.map(resolved -> resolved.summary().summaryMarkdown()).orElse(null);
        String title = task == null ? null : task.title();
        String status = task == null ? null : task.status();
        String turns = PreviousTurns.block(conversation);
        String rules = conversation.isEmpty() ? "" : PreviousTurns.CHANGE_RULE;
        boolean detailed = properties.getTaskHelp().isEnabled();
        String system = (detailed ? AiChecklistPrompts.systemWithDetails(language)
                : AiChecklistPrompts.system(language)) + rules;
        String userPrompt = AiChecklistPrompts.user(title, status, storedSummary, "") + turns;
        List<String> existing = detailed ? existingItems(workspaceId, taskId) : List.of();
        if (detailed) {
            // The marks of the other task text would make a short title harder to read.
            title = title == null ? null : secrets.sanitize(title);
            userPrompt = AiChecklistPrompts.user(title, status, storedSummary, "") + turns;
            int room = properties.getChat().getMaxPromptChars() - system.length() - userPrompt.length()
                    - AiChatGateway.structuredFormatOverheadChars(AiChecklistDraft.class) - 1;
            userPrompt = AiChecklistPrompts.user(title, status, storedSummary, AiChecklistPrompts.details(secrets,
                    existing, threadOf(workspaceId, taskId), Math.max(0, room))) + turns;
        }
        UnaryOperator<AiChecklistDraft> check = !detailed ? AiChecklistValidator::normalize
                : draft -> !existing.isEmpty() && draft != null && draft.items() != null && draft.items().isEmpty()
                        ? draft : AiChecklistValidator.withoutRepeats(AiChecklistValidator.normalize(draft), existing);

        int attempts = properties.getAiChecklist().getMaxOutputAttempts();
        for (int attemptNumber = 1; attemptNumber <= attempts; attemptNumber++) {
            try {
                AiStructuredCompletion<AiChecklistDraft> completion = gateway.completeEntity(
                        AiFeature.AI_CHECKLIST, system, userPrompt, AiChecklistDraft.class,
                        properties.getAiChecklist().getMaxOutputTokens(), check);
                AiChecklistDraft draft = completion.entity();
                if (draft.items().isEmpty()) {
                    throw AiApiException.conflict("AI_CHECKLIST_COMPLETE", "The checklist already covers these steps.");
                }
                log.info("AI checklist proposed userId={} workspaceId={} taskId={} items={} ciGrounded={} attempt={} "
                                + "model={}", userId, workspaceId, taskId, draft.items().size(), ciContext.isPresent(),
                        attemptNumber, completion.model());
                return new AiChecklistProposal(workspaceId, taskId, draft.items(),
                        outcomes.shown(AiFeature.AI_CHECKLIST, workspaceId, completion.model()));
            } catch (AiMalformedOutputException malformed) {
                log.warn("AI checklist answer unusable userId={} workspaceId={} taskId={} attempt={}/{} reason={}",
                        userId, workspaceId, taskId, attemptNumber, attempts, malformed.getMessage());
            }
        }
        throw AiApiException.outputInvalid();
    }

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

    /** Without them the proposal would repeat what is there, so a failure ends the request. */
    private List<String> existingItems(UUID workspaceId, UUID taskId) {
        try {
            return boardApi.findTaskChecklist(workspaceId, taskId);
        } catch (RuntimeException failure) {
            log.error("Checklist could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    /** Optional grounding, as {@link #taskOf}. */
    private TaskCommentThread threadOf(UUID workspaceId, UUID taskId) {
        try {
            return boardApi.findTaskCommentThread(workspaceId, taskId, MAX_COMMENTS).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Description and comments could not be read for grounding taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            return null;
        }
    }

    /** Optional grounding only: a proposal does not require the task details to be readable. */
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
