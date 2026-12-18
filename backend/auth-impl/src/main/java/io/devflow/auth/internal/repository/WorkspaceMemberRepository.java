package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link WorkspaceMemberEntity}.
 */
@Repository
public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMemberEntity, UUID> {

    Optional<WorkspaceMemberEntity> findByWorkspaceIdAndUserId(UUID workspaceId, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m from WorkspaceMemberEntity m
            where m.workspace.id = :workspaceId and m.user.id = :userId
            """)
    Optional<WorkspaceMemberEntity> findByWorkspaceIdAndUserIdForUpdate(
            @Param("workspaceId") UUID workspaceId, @Param("userId") UUID userId);

    boolean existsByWorkspaceIdAndUserId(UUID workspaceId, UUID userId);

    List<WorkspaceMemberEntity> findAllByWorkspaceId(UUID workspaceId);

    Page<WorkspaceMemberEntity> findAllByWorkspace_IdAndUser_FullNameContainingIgnoreCaseOrderByUser_FullNameAscUser_IdAsc(
            UUID workspaceId, String fullName, Pageable pageable);

    List<WorkspaceMemberEntity> findAllByUserId(UUID userId);

    @Query("SELECT m.workspace.id FROM WorkspaceMemberEntity m WHERE m.user.id = :userId")
    List<UUID> findWorkspaceIdsByUserId(@Param("userId") UUID userId);

    long countByWorkspaceIdAndUserIdNot(UUID workspaceId, UUID userId);

    /** Explicit member cleanup for H2 FK parity alongside PostgreSQL ON DELETE CASCADE (T-064). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM WorkspaceMemberEntity m WHERE m.workspace.id = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM WorkspaceMemberEntity m WHERE m.workspace.id IN :workspaceIds")
    int deleteByWorkspaceIdIn(@Param("workspaceIds") Collection<UUID> workspaceIds);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM WorkspaceMemberEntity m WHERE m.user.id = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
