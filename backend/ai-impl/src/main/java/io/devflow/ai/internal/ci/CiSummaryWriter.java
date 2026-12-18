package io.devflow.ai.internal.ci;

import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.ci.CiFailureSummarizerService.CiSummaryResult;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists CI failure summaries inside one transaction that is fenced against concurrent workspace
 * erasure (T-064 Pattern C). Keeping persistence in a proxied bean ensures the shared {@code 0x7064}
 * lifecycle lock taken by the fence is held until the insert or upgrade commits or rolls back.
 */
@Component
public class CiSummaryWriter {

    /** Upper bound on one summary insert or in-place fallback upgrade. */
    static final int WRITE_TIMEOUT_SECONDS = 10;

    private static final Logger log = LoggerFactory.getLogger(CiSummaryWriter.class);

    private final CiSummaryRepository repository;
    private final AiWorkspaceWriteFence writeFence;

    public CiSummaryWriter(CiSummaryRepository repository, AiWorkspaceWriteFence writeFence) {
        this.repository = repository;
        this.writeFence = writeFence;
    }

    @Transactional(timeout = WRITE_TIMEOUT_SECONDS)
    public void save(CiSummaryEntity entity) {
        // Legacy summaries without a workspace are not workspace-scoped and cannot take a workspace lease.
        if (entity.getWorkspaceId() != null) {
            writeFence.require(entity.getWorkspaceId());
        }
        repository.saveAndFlush(entity);
    }

    /**
     * Upgrades a persisted {@link CiSummarySource#FALLBACK} summary in place to {@link CiSummarySource#LLM}
     * inside a fenced transaction, holding shared {@code 0x7064} leases for every non-null old and new
     * workspace until commit or rollback.
     */
    @Transactional(timeout = WRITE_TIMEOUT_SECONDS)
    public CiSummaryResult upgradeFallback(
            String pipelineId,
            UUID expectedWorkspaceId,
            UUID workspaceId,
            String providerRunId,
            Integer runAttempt,
            String repo,
            String commitSha,
            String summaryMarkdown) {
        // Acquire shared 0x7064 locks in canonical order before FOR UPDATE to match Auth erasure
        // (0x7064 exclusive -> DELETE ai_ci_summaries) and prevent AB-BA deadlocks.
        writeFence.requireAll(Arrays.asList(expectedWorkspaceId, workspaceId));
        Optional<CiSummaryEntity> locked = repository.findByPipelineIdForUpdate(pipelineId);
        if (locked.isEmpty()) {
            log.info("Fallback CI summary disappeared before upgrade for pipeline={}, skipping", pipelineId);
            return new CiSummaryResult(summaryMarkdown, false);
        }
        CiSummaryEntity entity = locked.get();
        if (entity.getSource() != CiSummarySource.FALLBACK) {
            log.info("CI summary already upgraded to LLM for pipeline={}, returning existing entry", pipelineId);
            return new CiSummaryResult(entity.getSummaryMarkdown(), false);
        }
        UUID currentWorkspaceId = entity.getWorkspaceId();
        if (currentWorkspaceId != null
                && !currentWorkspaceId.equals(expectedWorkspaceId)
                && !currentWorkspaceId.equals(workspaceId)) {
            writeFence.require(currentWorkspaceId);
        }
        entity.upgradeToLlm(workspaceId, providerRunId, runAttempt, repo, commitSha, summaryMarkdown);
        repository.save(entity);
        return new CiSummaryResult(summaryMarkdown, true);
    }
}
