package io.devflow.ai.internal.ci;

import io.devflow.ai.internal.AiWorkspaceWriteFence;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists CI failure summaries inside one transaction that is fenced against concurrent workspace
 * erasure (T-064 Pattern C). Keeping persistence in a proxied bean ensures the shared {@code 0x7064}
 * lifecycle lock taken by the fence is held until the insert commits or rolls back.
 */
@Component
public class CiSummaryWriter {

    /** Upper bound on one summary insert. */
    static final int WRITE_TIMEOUT_SECONDS = 10;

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
        repository.save(entity);
    }
}
