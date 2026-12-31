package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskAttachmentStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence operations for Board-owned task attachments (T-067). */
@Repository
public interface TaskAttachmentRepository extends JpaRepository<TaskAttachmentEntity, UUID> {

    Optional<TaskAttachmentEntity> findByIdAndTaskId(UUID id, UUID taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from TaskAttachmentEntity a where a.id = :id and a.taskId = :taskId")
    Optional<TaskAttachmentEntity> findByIdAndTaskIdForUpdate(
            @Param("id") UUID id, @Param("taskId") UUID taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select a from TaskAttachmentEntity a where a.id = :id")
    Optional<TaskAttachmentEntity> claimForSweep(@Param("id") UUID id);

    Optional<TaskAttachmentEntity> findByIdAndStatus(UUID id, TaskAttachmentStatus status);

    List<TaskAttachmentEntity> findAllByTaskIdAndStatusOrderByCreatedAtAscIdAsc(
            UUID taskId, TaskAttachmentStatus status);

    List<TaskAttachmentEntity> findAllByCommentIdInAndStatusOrderByCreatedAtAscIdAsc(
            Collection<UUID> commentIds, TaskAttachmentStatus status);

    List<TaskAttachmentEntity> findAllByCommentId(UUID commentId);

    /** Links only the author's own confirmed files of the task that no comment holds yet. */
    @Modifying(flushAutomatically = true)
    @Query("""
            update TaskAttachmentEntity a set a.commentId = :commentId
            where a.id in :ids and a.taskId = :taskId and a.uploaderId = :uploaderId and a.commentId is null
              and a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.READY
            """)
    int linkToComment(@Param("commentId") UUID commentId, @Param("taskId") UUID taskId,
            @Param("uploaderId") UUID uploaderId, @Param("ids") Collection<UUID> ids);

    @Query("""
            select new io.devflow.board.internal.repository.TaskAttachmentCountRow(a.taskId, count(a.id))
            from TaskAttachmentEntity a
            where a.taskId in :taskIds and a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.READY
            group by a.taskId
            """)
    List<TaskAttachmentCountRow> countReadyByTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    @Query("""
            select count(a.id)
            from TaskAttachmentEntity a
            where a.taskId = :taskId
              and (a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.READY
                   or (a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.PENDING
                       and a.expiresAt is not null and a.expiresAt > :now))
            """)
    long countActiveForTask(@Param("taskId") UUID taskId, @Param("now") Instant now);

    @Query("""
            select coalesce(sum(a.byteSize), 0)
            from TaskAttachmentEntity a
            where a.workspaceId = :workspaceId
              and (a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.READY
                   or (a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.PENDING
                       and a.expiresAt is not null and a.expiresAt > :now))
            """)
    long sumActiveBytesForWorkspace(@Param("workspaceId") UUID workspaceId, @Param("now") Instant now);

    @Query("""
            select a.id
            from TaskAttachmentEntity a
            where a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.PENDING
              and a.expiresAt is not null and a.expiresAt <= :now
            order by a.expiresAt asc, a.id asc
            """)
    List<UUID> findExpiredPendingIds(@Param("now") Instant now, Pageable pageable);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskAttachmentEntity a
            where a.id = :id and a.status = io.devflow.board.internal.entity.TaskAttachmentStatus.PENDING
            """)
    int deleteIfPending(@Param("id") UUID id);

    List<TaskAttachmentEntity> findAllByTaskId(UUID taskId);

    List<TaskAttachmentEntity> findAllByWorkspaceId(UUID workspaceId);

    List<TaskAttachmentEntity> findByWorkspaceIdOrderByIdAsc(UUID workspaceId, Pageable pageable);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskAttachmentEntity a where a.id in :ids")
    int deleteByIdIn(@Param("ids") Collection<UUID> ids);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskAttachmentEntity a where a.taskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskAttachmentEntity a where a.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);

    /** GDPR user erasure: anonymize uploader_id on surviving attachments. */
    @Modifying(flushAutomatically = true)
    @Query("update TaskAttachmentEntity a set a.uploaderId = :replacement where a.uploaderId = :userId")
    int replaceUploader(@Param("userId") UUID userId, @Param("replacement") UUID replacement);
}
