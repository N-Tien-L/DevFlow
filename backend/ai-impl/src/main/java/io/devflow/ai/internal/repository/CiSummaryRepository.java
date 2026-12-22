package io.devflow.ai.internal.repository;

import io.devflow.ai.internal.entity.CiSummaryEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link CiSummaryEntity}.
 */
@Repository
public interface CiSummaryRepository extends JpaRepository<CiSummaryEntity, UUID> {

    boolean existsByPipelineId(String pipelineId);

    Optional<CiSummaryEntity> findByPipelineId(String pipelineId);

    /** Locks the summary row for serialized in-place {@code FALLBACK -> LLM} upgrades (T-080). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM CiSummaryEntity s WHERE s.pipelineId = :pipelineId")
    Optional<CiSummaryEntity> findByPipelineIdForUpdate(@Param("pipelineId") String pipelineId);

    /** Workspace-scoped lookup (T-035); rows without a workspace never match. */
    Optional<CiSummaryEntity> findByWorkspaceIdAndPipelineId(UUID workspaceId, String pipelineId);

    /** Latest failed attempt of a provider run in a workspace (T-035); rows without a workspace never match. */
    Optional<CiSummaryEntity> findFirstByWorkspaceIdAndProviderRunIdOrderByRunAttemptDescCreatedAtDesc(
            UUID workspaceId, String providerRunId);

    /** Deletes every summary owned by an erased workspace (T-064); legacy null-workspace rows never match. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from CiSummaryEntity s where s.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
