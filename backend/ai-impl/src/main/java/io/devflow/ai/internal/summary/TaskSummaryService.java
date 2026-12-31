package io.devflow.ai.internal.summary;

import io.devflow.ai.api.TaskSummaryGitContext;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.api.TaskSummaryRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.qa.PreviousTurns;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.summary.TaskSummaryPromptBudgeter.BudgetedPrompt;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskGitCiSummary;
import io.devflow.gitci.api.TaskGitCommitSummary;
import io.devflow.gitci.api.TaskGitPrSummary;
import io.devflow.gitci.api.TaskGitSummary;
import io.devflow.gitci.api.TaskGitSummaryBatchResponse;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Produces a structured, reviewable 4-section summary of a card's comment thread and optional Git/CI context
 * (T-073). Strictly read-only: holds no write collaborators and never persists output or mutates the board.
 *
 * <p>Anti-oracle authorization order (design D1):
 * <ol>
 *   <li>Verify authenticated caller ({@code 401}) and non-null {@code taskId} ({@code 400}).</li>
 *   <li>If optional {@code request.workspaceId()} is supplied, verify live membership in it first.</li>
 *   <li>Resolve {@link BoardApi#findTaskContext(UUID)}. If missing, mismatched with {@code request.workspaceId()},
 *       or caller is not a live member of the real workspace, return uniform {@code 403 WORKSPACE_ACCESS_DENIED}
 *       without reading comments, Git/CI, or calling the model.</li>
 *   <li>After membership passes, reject archived tasks/boards ({@code !active}) with {@code 409 TASK_ARCHIVED}.</li>
 *   <li>Load bounded comment thread and optional Git/CI summary. If zero comments and no Git context exist,
 *       return {@code 400 AI_SUMMARY_NO_INPUT} without calling the model or consuming rate-limit quota.</li>
 *   <li>Check shared per-user {@link AiRateLimiter} ({@code 429}), budget the prompt dynamically within
 *       {@code maxPromptChars}, call the model with up to {@code maxOutputAttempts}, and combine validated model
 *       sections with server-computed metadata.</li>
 * </ol>
 *
 * <p>Logs never include user identifiers, prompt text, comment bodies, Git messages, or model answers.
 */
@Service
public class TaskSummaryService {

    private static final Logger log = LoggerFactory.getLogger(TaskSummaryService.class);

    private static final String RESULT_SUCCESS = "success";
    private static final String RESULT_FORBIDDEN = "forbidden";
    private static final String RESULT_TASK_ARCHIVED = "task_archived";
    private static final String RESULT_NO_INPUT = "no_input";
    private static final String RESULT_RATE_LIMITED = "rate_limited";
    private static final String RESULT_INVALID_OUTPUT = "invalid_output";
    private static final String RESULT_PROVIDER_UNAVAILABLE = "provider_unavailable";
    private static final String RESULT_ERROR = "error";

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final BoardApi boardApi;
    private final GitCiApi gitCiApi;
    private final AiProperties properties;
    private final MeterRegistry registry;

    @Autowired
    public TaskSummaryService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            BoardApi boardApi,
            GitCiApi gitCiApi,
            AiProperties properties,
            ObjectProvider<MeterRegistry> registryProvider) {
        this(gateway, rateLimiter, membership, boardApi, gitCiApi, properties,
                registryProvider.getIfAvailable(SimpleMeterRegistry::new));
    }

    /** Package-private test seam accepting an explicit {@link MeterRegistry}. */
    TaskSummaryService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            BoardApi boardApi,
            GitCiApi gitCiApi,
            AiProperties properties,
            MeterRegistry registry) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.boardApi = boardApi;
        this.gitCiApi = gitCiApi;
        this.properties = properties;
        this.registry = registry;
    }

    public TaskSummaryProposal summarize(UUID userId, UUID taskId, TaskSummaryRequest request) {
        return summarize(userId, taskId, request, "");
    }

    /** {@code conversation} holds rendered earlier turns, for the assistant. Empty leaves the prompt as it is. */
    public TaskSummaryProposal summarize(UUID userId, UUID taskId, TaskSummaryRequest request, String conversation) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (taskId == null) {
            throw AiApiException.badRequest("TASK_REQUIRED", "taskId is required.");
        }

        String result = RESULT_ERROR;
        try {
            // D1: Anti-oracle workspace authorization strictly before reading comments, Git, or calling the model.
            UUID requestedWorkspaceId = request == null ? null : request.workspaceId();
            if (requestedWorkspaceId != null) {
                membership.requireMember(userId, requestedWorkspaceId);
            }

            TaskContext context = loadTaskContext(taskId);
            if (context == null) {
                throw AiApiException.forbidden();
            }
            if (requestedWorkspaceId != null) {
                if (!requestedWorkspaceId.equals(context.workspaceId())) {
                    throw AiApiException.forbidden();
                }
            } else {
                membership.requireMember(userId, context.workspaceId());
            }

            if (!context.active()) {
                throw AiApiException.conflict("TASK_ARCHIVED",
                        "This task is archived, so it cannot be summarized.");
            }

            // Shared per-user AI rate limit (D9) enforced immediately after authz/archive checks so
            // exhausted callers cannot trigger unbounded Board comment, Auth display-name, or GitCI reads.
            rateLimiter.check(userId, AiFeature.TASK_SUMMARY.tag());

            UUID workspaceId = context.workspaceId();
            TaskCommentThread thread = loadCommentThread(workspaceId, taskId);
            if (thread == null) {
                throw AiApiException.forbidden();
            }
            if (!thread.active()) {
                throw AiApiException.conflict("TASK_ARCHIVED",
                        "This task is archived, so it cannot be summarized.");
            }

            int totalComments = Math.max(thread.totalCommentCount(), thread.comments().size());
            GitLookupResult gitLookup = loadOptionalGitContext(workspaceId, taskId);
            TaskSummaryGitContext gitContext = gitLookup.gitContext();

            if (totalComments == 0 && gitContext == null) {
                if (gitLookup.failed()) {
                    throw AiApiException.serviceUnavailable("GITCI_DATA_UNAVAILABLE",
                            "Linked Git and CI activity could not be loaded. Please try again later.");
                }
                throw AiApiException.badRequest("AI_SUMMARY_NO_INPUT",
                        "This task has no comments or linked Git/CI activity to summarize.");
            }

            BudgetedPrompt budgeted = TaskSummaryPromptBudgeter.assemble(
                    thread, gitContext,
                    properties.getChat().getMaxPromptChars() - PreviousTurns.block(conversation).length()
                            - (conversation.isEmpty() ? 0 : PreviousTurns.CHANGE_RULE.length()));

            boolean effectiveGitIncluded = budgeted.gitContextIncluded();
            TaskSummaryGitContext effectiveGitContext = effectiveGitIncluded ? gitContext : null;

            TaskSummaryProposal proposal = generate(
                    workspaceId, taskId, budgeted, effectiveGitIncluded, effectiveGitContext, conversation);
            result = RESULT_SUCCESS;
            return proposal;
        } catch (AiApiException failure) {
            result = switch (failure.code()) {
                case "WORKSPACE_ACCESS_DENIED" -> RESULT_FORBIDDEN;
                case "TASK_ARCHIVED" -> RESULT_TASK_ARCHIVED;
                case "AI_SUMMARY_NO_INPUT" -> RESULT_NO_INPUT;
                case "AI_RATE_LIMITED" -> RESULT_RATE_LIMITED;
                case "AI_INVALID_RESPONSE" -> RESULT_INVALID_OUTPUT;
                default -> RESULT_ERROR;
            };
            throw failure;
        } catch (AiProviderUnavailableException unavailable) {
            result = RESULT_PROVIDER_UNAVAILABLE;
            throw unavailable;
        } finally {
            registry.counter("devflow.ai.task_summary", "result", result).increment();
        }
    }

    private TaskSummaryProposal generate(
            UUID workspaceId,
            UUID taskId,
            BudgetedPrompt budgeted,
            boolean gitContextIncluded,
            TaskSummaryGitContext gitContext,
            String conversation) {
        String system = budgeted.systemPrompt() + (conversation.isEmpty() ? "" : PreviousTurns.CHANGE_RULE);
        String user = budgeted.userPrompt() + PreviousTurns.block(conversation);
        int attempts = properties.getTaskSummary().getMaxOutputAttempts();
        int maxTokens = properties.getTaskSummary().getMaxOutputTokens();

        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                AiStructuredCompletion<TaskSummaryLlmDraft> completion = gateway.completeEntityWithSystemSchema(
                        AiFeature.TASK_SUMMARY,
                        system,
                        user,
                        TaskSummaryLlmDraft.class,
                        maxTokens,
                        TaskSummaryValidator::normalize);
                TaskSummaryLlmDraft draft = completion.entity();
                log.info("Task summary generated workspaceId={} taskId={} includedComments={} totalComments={} "
                                + "truncated={} strategy={} gitIncluded={} attempt={} model={}",
                        workspaceId, taskId, budgeted.includedCommentCount(), budgeted.totalCommentCount(),
                        budgeted.truncated(), budgeted.selectionStrategy(), gitContextIncluded, attempt,
                        completion.model());
                return new TaskSummaryProposal(
                        workspaceId,
                        taskId,
                        draft.overview(),
                        draft.decisions(),
                        draft.openQuestions(),
                        draft.nextActions(),
                        budgeted.includedCommentCount(),
                        budgeted.totalCommentCount(),
                        budgeted.truncated(),
                        budgeted.selectionStrategy(),
                        gitContextIncluded,
                        gitContext);
            } catch (AiMalformedOutputException malformed) {
                log.warn("Task summary answer unusable workspaceId={} taskId={} attempt={}/{} reason={}",
                        workspaceId, taskId, attempt, attempts, malformed.getMessage());
            }
        }
        throw AiApiException.invalidResponse();
    }

    private TaskContext loadTaskContext(UUID taskId) {
        try {
            return boardApi.findTaskContext(taskId).orElse(null);
        } catch (RuntimeException failure) {
            log.error("Task context could not be read taskId={} exceptionType={}",
                    taskId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    private TaskCommentThread loadCommentThread(UUID workspaceId, UUID taskId) {
        try {
            return boardApi.findTaskCommentThread(workspaceId, taskId, TaskCommentThread.MAX_COMMENTS).orElse(null);
        } catch (RuntimeException failure) {
            log.error("Task comment thread could not be read workspaceId={} taskId={} exceptionType={}",
                    workspaceId, taskId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    private GitLookupResult loadOptionalGitContext(UUID workspaceId, UUID taskId) {
        try {
            TaskGitSummaryBatchResponse response = gitCiApi.findTaskGitSummaries(workspaceId, List.of(taskId));
            if (response == null || response.items() == null || response.items().isEmpty()) {
                return GitLookupResult.none();
            }
            Optional<TaskGitSummary> matching = response.items().stream()
                    .filter(item -> item != null && taskId.equals(item.taskId()))
                    .findFirst();
            if (matching.isEmpty()) {
                return GitLookupResult.none();
            }
            TaskGitSummary summary = matching.get();
            if (!hasGitActivity(summary)) {
                return GitLookupResult.none();
            }
            return GitLookupResult.found(projectGitContext(summary));
        } catch (RuntimeException failure) {
            log.warn("Optional Git/CI summary could not be read workspaceId={} taskId={} exceptionType={}",
                    workspaceId, taskId, failure.getClass().getSimpleName());
            return GitLookupResult.failedLookup();
        }
    }

    private static boolean hasGitActivity(TaskGitSummary summary) {
        return summary.commitCount() > 0 || summary.prCount() > 0 || summary.ci() != null;
    }

    private static TaskSummaryGitContext projectGitContext(TaskGitSummary summary) {
        TaskGitCommitSummary commit = summary.latestCommit();
        TaskGitPrSummary pr = summary.primaryPr();
        TaskGitCiSummary ci = summary.ci();
        return new TaskSummaryGitContext(
                summary.commitCount(),
                commit == null ? null : sanitizeNullable(commit.shortSha()),
                commit == null ? null : sanitizeNullable(commit.messagePreview()),
                commit == null ? null : commit.committedAt(),
                summary.prCount(),
                summary.openPrCount(),
                pr == null ? null : pr.prNumber(),
                pr == null ? null : sanitizeNullable(pr.title()),
                pr == null ? null : sanitizeNullable(pr.status()),
                ci == null ? null : sanitizeNullable(ci.status()),
                ci == null ? null : sanitizeNullable(ci.providerConclusion()),
                ci != null && ci.staleForLatestCommit());
    }

    private static String sanitizeNullable(String value) {
        if (value == null) {
            return null;
        }
        String sanitized = AiTextSanitizer.sanitizeSingleLine(value);
        return sanitized.isEmpty() ? null : sanitized;
    }

    private record GitLookupResult(TaskSummaryGitContext gitContext, boolean failed) {
        static GitLookupResult none() {
            return new GitLookupResult(null, false);
        }

        static GitLookupResult found(TaskSummaryGitContext context) {
            return new GitLookupResult(context, false);
        }

        static GitLookupResult failedLookup() {
            return new GitLookupResult(null, true);
        }
    }
}
