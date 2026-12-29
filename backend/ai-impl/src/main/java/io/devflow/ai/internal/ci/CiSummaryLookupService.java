package io.devflow.ai.internal.ci;

import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read-only, workspace-scoped lookup of stored CI failure summaries (T-035, design D3). Membership is checked
 * before any read; only rows recorded for that workspace match, so another workspace's pipeline and a legacy row
 * without a workspace look exactly like a pipeline that does not exist. Never calls the model or the CI provider:
 * summaries are produced when {@code CiFailureDetectedEvent} arrives.
 */
@Service
public class CiSummaryLookupService {

    /** Same bound as {@code ai_ci_summaries.pipeline_id}. */
    static final int MAX_PIPELINE_ID_LENGTH = 255;

    private static final Logger log = LoggerFactory.getLogger(CiSummaryLookupService.class);

    private final StoredCiSummaries attempts;
    private final StoredCiSummaries runs;
    private final WorkspaceMembershipChecker membership;

    @Autowired
    public CiSummaryLookupService(CiSummaryRepository repository, WorkspaceMembershipChecker membership) {
        this((workspaceId, id) -> repository.findByWorkspaceIdAndPipelineId(workspaceId, id)
                        .map(CiSummaryLookupService::toSummary),
                (workspaceId, id) -> repository
                        .findFirstByWorkspaceIdAndProviderRunIdOrderByRunAttemptDescCreatedAtDesc(workspaceId, id)
                        .map(CiSummaryLookupService::toSummary), membership);
    }

    /**
     * @param attempts finds a summary by DevFlow's own attempt ID
     * @param runs     finds the newest attempt's summary by the CI provider's run ID
     */
    public CiSummaryLookupService(StoredCiSummaries attempts, StoredCiSummaries runs,
            WorkspaceMembershipChecker membership) {
        this.attempts = attempts;
        this.runs = runs;
        this.membership = membership;
    }

    @Transactional(readOnly = true)
    public CiFailureSummary lookup(UUID userId, UUID workspaceId, String rawPipelineId) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (workspaceId == null) {
            throw AiApiException.badRequest("WORKSPACE_REQUIRED", "workspaceId is required.");
        }
        String pipelineId = rawPipelineId == null ? "" : rawPipelineId.strip();
        if (pipelineId.isEmpty()) {
            throw AiApiException.badRequest("PIPELINE_REQUIRED", "pipelineId is required.");
        }
        if (pipelineId.length() > MAX_PIPELINE_ID_LENGTH) {
            throw AiApiException.badRequest("PIPELINE_ID_TOO_LONG",
                    "pipelineId must not exceed " + MAX_PIPELINE_ID_LENGTH + " characters.");
        }
        membership.requireMember(userId, workspaceId);

        // DevFlow's internal attempt id first, then the provider run id agents know (latest failed attempt).
        return attempts.find(workspaceId, pipelineId).or(() -> runs.find(workspaceId, pipelineId))
                .orElseThrow(() -> {
                    log.info("CI summary not found userId={} workspaceId={}", userId, workspaceId);
                    return AiApiException.notFound("CI_SUMMARY_NOT_FOUND", "No CI failure summary is recorded "
                            + "for this run in this workspace. Summaries appear shortly after a failure is detected; "
                            + "if the run failed minutes ago and is still missing, it was not summarized.");
                });
    }

    private static CiFailureSummary toSummary(CiSummaryEntity entity) {
        return new CiFailureSummary(entity.getPipelineId(), entity.getWorkspaceId(), entity.getProviderRunId(),
                entity.getRunAttempt(), entity.getRepo(), entity.getCommitSha(), entity.getSummaryMarkdown(),
                entity.getCreatedAt());
    }
}
