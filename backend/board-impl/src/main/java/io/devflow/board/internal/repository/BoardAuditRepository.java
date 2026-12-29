package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardAuditEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface BoardAuditRepository extends JpaRepository<BoardAuditEntity, UUID> {

    /**
     * Anonymises a deleted user's audit rows (T-009): the actor becomes the placeholder and the client IP is
     * dropped; what happened to which resource is kept.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update BoardAuditEntity audit set audit.actorId = :replacement, audit.clientIp = null
            where audit.actorId = :userId
            """)
    int anonymiseActor(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    /** Locks a workspace's audit rows in {@code id ASC} order (Level 7 in the global lock hierarchy, T-064). */
    @Query(
            value = "SELECT id FROM board_audit_events WHERE workspace_id = :workspaceId ORDER BY id ASC FOR UPDATE",
            nativeQuery = true)
    List<UUID> lockIdsByWorkspaceIdOrderByIdAsc(@Param("workspaceId") UUID workspaceId);

    @Query("select audit.id from BoardAuditEntity audit where audit.actorId = :userId order by audit.id asc")
    List<UUID> findIdsByActorIdOrderByIdAsc(@Param("userId") UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update BoardAuditEntity audit set audit.actorId = :replacement, audit.clientIp = null
            where audit.id = :id and audit.actorId = :userId
            """)
    int anonymiseRowById(
            @Param("id") UUID id,
            @Param("userId") UUID userId,
            @Param("replacement") UUID replacement);

    /**
     * Synchronously anonymizes a deleted user's Board audit rows in strict {@code id ASC} order (Level 7)
     * so row locks never invert against workspace erasure (T-064).
     */
    default int anonymiseActorOrdered(UUID userId, UUID replacement) {
        int updated = 0;
        for (UUID id : findIdsByActorIdOrderByIdAsc(userId)) {
            updated += anonymiseRowById(id, userId, replacement);
        }
        return updated;
    }

    /** Removes the audit trail of a deleted workspace (T-009). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardAuditEntity audit where audit.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
