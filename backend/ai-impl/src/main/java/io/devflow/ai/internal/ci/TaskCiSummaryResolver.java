package io.devflow.ai.internal.ci;

import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.api.TaskCiFailure;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single shared task-failure summary resolver (T-060 O2/O5): used by the MCP tool {@code lookupTaskFailure} and
 * by the REST suggested-fix/checklist services, so selection, task-link verification and transient/terminal
 * diagnostics cannot drift between the two access paths.
 *
 * <p>Rules this class enforces:
 * <ol>
 *   <li><b>Membership first, fail closed.</b> {@link #lookupLatestForMcp} validates its inputs and calls
 *       {@link WorkspaceMembershipChecker#requireMember} before any GitCI, summary or board read. A missing or
 *       ambiguous decision stays a 503; it never degrades into a read.</li>
 *   <li><b>Chronology comes from GitCI, never from this module.</b> The winning failed attempt is selected by
 *       {@link GitCiApi#findLatestFailedAttemptForTask} ({@code COALESCE(finished_at, started_at, created_at) DESC,
 *       run_attempt DESC, id DESC}), so a newer run at attempt 1 beats an older run at attempt 2 and a newer pending
 *       attempt is never displaced by an older summarized one.</li>
 *   <li><b>Exact-attempt summary read only.</b> The stored summary is read with
 *       {@link StoredCiSummaries#find} using the winning attempt's internal UUID. The
 *       provider-run fallback ({@code findFirstByWorkspaceIdAndProviderRunId...}) is deliberately never used here: it
 *       would return attempt 1's summary for a rerun whose attempt 2 has none yet.</li>
 *   <li><b>Select first, classify second.</b> Missing summaries are classified from the attempt's own
 *       {@code log_status} across the whole V19 CHECK domain plus the "no aggregate failure row" null case.</li>
 *   <li><b>Never probe Board (O4).</b> A task that is foreign or unlinked with pre-V39 history looks exactly like
 *       one that does not exist, so the MCP path cannot leak foreign-task existence as {@code FORBIDDEN}.</li>
 * </ol>
 *
 * <p>Read-only throughout: never starts a summarization, never calls the model, never writes to the board.
 */
@Service
public class TaskCiSummaryResolver {

    /** Every value of the V19 {@code ck_ci_log_status} CHECK constraint. */
    public static final List<String> LOG_STATUSES = List.of(
            "LEGACY", "PENDING", "FETCHING", "READY", "RETRY_WAIT",
            "FAILED", "PERMISSION_DENIED", "UNAVAILABLE", "EXPIRED");

    /** The log is on its way; the caller should retry. */
    public static final List<String> TRANSIENT_LOG_STATUSES = List.of("PENDING", "FETCHING", "RETRY_WAIT");

    /** Log capture ended; a summary will never appear for this attempt. */
    public static final List<String> TERMINAL_LOG_STATUSES =
            List.of("FAILED", "PERMISSION_DENIED", "UNAVAILABLE", "EXPIRED", "LEGACY");

    static final String CI_SUMMARY_NOT_FOUND = "CI_SUMMARY_NOT_FOUND";

    private static final String NO_LINKED_FAILURE = "No linked CI failure is recorded for this task in this "
            + "workspace. Failures recorded prior to V39 are not backfilled.";

    private static final String STILL_PROCESSING =
            "The CI failure log for this attempt is still being processed. Please retry shortly.";

    private static final String SUMMARIZING =
            "The CI failure log is ready and is currently being summarized. Please retry shortly.";

    private static final Logger log = LoggerFactory.getLogger(TaskCiSummaryResolver.class);

    private final GitCiApi gitCiApi;
    private final StoredCiSummaries summaries;
    private final WorkspaceMembershipChecker membership;

    @Autowired
    public TaskCiSummaryResolver(GitCiApi gitCiApi, CiSummaryRepository summaries,
            WorkspaceMembershipChecker membership) {
        this(gitCiApi, (StoredCiSummaries) (workspaceId, pipelineId) -> summaries
                .findByWorkspaceIdAndPipelineId(workspaceId, pipelineId).map(TaskCiSummaryResolver::toSummary),
                membership);
    }

    public TaskCiSummaryResolver(GitCiApi gitCiApi, StoredCiSummaries summaries,
            WorkspaceMembershipChecker membership) {
        this.gitCiApi = gitCiApi;
        this.summaries = summaries;
        this.membership = membership;
    }

    /**
     * MCP path (T-060 O3a/O4): validates the inputs, checks membership and resolves the task's newest linked failed
     * attempt, then returns that exact attempt's stored summary and evidence. There is no transaction around the reads,
     * because a failed read of the evidence would then take the summary with it.
     *
     * @param userId      the authenticated caller; must be a member of {@code workspaceId}
     * @param workspaceId the workspace the task and its CI failures are scoped to
     * @param taskId      DevFlow task whose newest linked failed attempt is resolved
     * @throws AiApiException 401 for a missing caller, 400 for a missing id, 403 for a non-member, 503 when the
     *                        membership decision or the GitCI read is unavailable, 404 when nothing is recorded
     */
    public TaskCiFailure lookupLatestForMcp(UUID userId, UUID workspaceId, UUID taskId) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (workspaceId == null) {
            throw AiApiException.badRequest("WORKSPACE_REQUIRED", "workspaceId is required.");
        }
        if (taskId == null) {
            throw AiApiException.badRequest("TASK_REQUIRED", "taskId is required.");
        }
        membership.requireMember(userId, workspaceId);

        TaskFailedCiAttempt attempt = latestAttempt(workspaceId, taskId, null);
        CiFailureSummary summary = storedSummary(workspaceId, attempt).orElse(null);
        String evidence = evidence(workspaceId, attempt);
        if (summary != null || evidence != null) {
            return new TaskCiFailure(attempt.providerRunId(), attempt.runAttempt(), attempt.repoName(),
                    attempt.commitSha(), summary, evidence);
        }
        log.info("CI summary not found userId={} workspaceId={} taskId={} logStatus={}", userId, workspaceId, taskId,
                attempt.logStatus());
        throw unavailableSummary(attempt);
    }

    /**
     * REST path (T-060 O5): the caller has already resolved the workspace from the task and authorized it, so this
     * method performs no membership check of its own. Both request branches go through the same selection and
     * classification rules as the MCP path.
     *
     * @param workspaceId        the authorized workspace
     * @param taskId             the task whose linked failed attempt is resolved
     * @param optionalPipelineId internal attempt UUID or provider run id, or null/blank for the newest linked attempt
     * @throws AiApiException 503 when GitCI cannot be read, 404 when the attempt or its summary is missing
     */
    @Transactional(readOnly = true)
    public ResolvedTaskCiSummary resolveForAuthorizedWorkspace(UUID workspaceId, UUID taskId,
            String optionalPipelineId) {
        TaskFailedCiAttempt attempt = latestAttempt(workspaceId, taskId, optionalPipelineId);
        return new ResolvedTaskCiSummary(attempt,
                storedSummary(workspaceId, attempt).orElseThrow(() -> unavailableSummary(attempt)));
    }

    /**
     * Checklist-grounding variant of {@link #resolveForAuthorizedWorkspace}: empty when the task has no linked failed
     * attempt or that attempt has no stored summary yet, because a checklist proposal does not require CI context.
     * A dependency failure still fails closed instead of degrading the proposal silently.
     */
    @Transactional(readOnly = true)
    public Optional<ResolvedTaskCiSummary> findOptionalSummaryForAuthorizedWorkspace(UUID workspaceId, UUID taskId,
            String optionalPipelineId) {
        Optional<TaskFailedCiAttempt> attempt = findAttempt(workspaceId, taskId, optionalPipelineId);
        return attempt.flatMap(found -> storedSummary(workspaceId, found).map(summary ->
                new ResolvedTaskCiSummary(found, summary)));
    }

    /** The newest linked failed attempt, summarized or not, for a caller that was already authorized. */
    public Optional<TaskFailedCiAttempt> findLatestAttempt(UUID workspaceId, UUID taskId) {
        return findAttempt(workspaceId, taskId, null);
    }

    private TaskFailedCiAttempt latestAttempt(UUID workspaceId, UUID taskId, String optionalPipelineId) {
        return findAttempt(workspaceId, taskId, optionalPipelineId)
                .orElseThrow(() -> AiApiException.notFound(CI_SUMMARY_NOT_FOUND, NO_LINKED_FAILURE));
    }

    private Optional<TaskFailedCiAttempt> findAttempt(UUID workspaceId, UUID taskId, String optionalPipelineId) {
        String pipelineId = optionalPipelineId == null ? "" : optionalPipelineId.strip();
        try {
            return pipelineId.isEmpty()
                    ? gitCiApi.findLatestFailedAttemptForTask(workspaceId, taskId)
                    : gitCiApi.findLinkedFailedAttemptForTask(workspaceId, taskId, pipelineId);
        } catch (RuntimeException failure) {
            // Fail closed: an unreadable CI store must never look like "no failure recorded".
            log.error("Task CI attempt read failed workspaceId={} taskId={} exceptionType={}", workspaceId, taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.serviceUnavailable("CI_DATA_UNAVAILABLE", "The CI failure data for this task could "
                    + "not be loaded. Please try again later.");
        }
    }

    /** Null when there is none or the read fails: the summary is useful without it. */
    private String evidence(UUID workspaceId, TaskFailedCiAttempt attempt) {
        try {
            return gitCiApi.findFailureEvidence(workspaceId, attempt.pipelineId()).map(CiEvidenceText::render).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("CI evidence read failed workspaceId={} pipelineId={} exceptionType={}", workspaceId,
                    attempt.pipelineId(), failure.getClass().getSimpleName());
            return null;
        }
    }

    /** Exact internal attempt id only — never the provider-run fallback (O2). */
    private Optional<CiFailureSummary> storedSummary(UUID workspaceId, TaskFailedCiAttempt attempt) {
        return summaries.find(workspaceId, attempt.pipelineId().toString());
    }

    /**
     * Classifies a missing summary from the attempt's own aggregate {@code log_status}: transient states invite a
     * retry, terminal states name the reason and state that a summary will not appear for this attempt.
     */
    private static AiApiException unavailableSummary(TaskFailedCiAttempt attempt) {
        String logStatus = attempt.logStatus() == null ? "" : attempt.logStatus().strip().toUpperCase();
        return switch (logStatus) {
            case "PENDING", "FETCHING", "RETRY_WAIT" -> AiApiException.notFound(CI_SUMMARY_NOT_FOUND,
                    STILL_PROCESSING);
            case "READY" -> AiApiException.notFound(CI_SUMMARY_NOT_FOUND, SUMMARIZING);
            case "FAILED", "PERMISSION_DENIED", "UNAVAILABLE", "EXPIRED", "LEGACY" ->
                    AiApiException.notFound(CI_SUMMARY_NOT_FOUND, terminalDetail(logStatus));
            default -> AiApiException.notFound(CI_SUMMARY_NOT_FOUND, terminalDetail("NO_FAILURE_RECORD"));
        };
    }

    private static String terminalDetail(String reason) {
        return "The CI failure log for this attempt ended in the terminal state " + reason
                + ", so a summary will not appear for this attempt.";
    }

    private static CiFailureSummary toSummary(CiSummaryEntity entity) {
        return new CiFailureSummary(entity.getPipelineId(), entity.getWorkspaceId(), entity.getProviderRunId(),
                entity.getRunAttempt(), entity.getRepo(), entity.getCommitSha(), entity.getSummaryMarkdown(),
                entity.getCreatedAt());
    }

    /**
     * A linked failed attempt together with its stored summary.
     *
     * @param attempt the winning (or explicitly linked) failed attempt
     * @param summary the stored summary of that exact attempt
     */
    public record ResolvedTaskCiSummary(TaskFailedCiAttempt attempt, CiFailureSummary summary) {
    }
}
