package io.devflow.ai.internal.repository;

import io.devflow.ai.internal.entity.TaskCompletionEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Completion-pace rows of the AI module (T-037). */
@Repository
public interface TaskCompletionRepository extends JpaRepository<TaskCompletionEntity, UUID> {

    /** Completions of a workspace after {@code since}; served by {@code (workspace_id, completed_at)}. */
    long countByWorkspaceIdAndCompletedAtAfter(UUID workspaceId, Instant since);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from TaskCompletionEntity c where c.taskId = :taskId")
    int deleteByTask(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from TaskCompletionEntity c where c.completedAt < :cutoff")
    int deleteCompletedBefore(@Param("cutoff") Instant cutoff);
}
