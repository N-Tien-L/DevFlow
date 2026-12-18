package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import jakarta.persistence.criteria.Predicate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spring Data JPA repository for {@link WorkspaceSecurityAuditEventEntity}.
 */
@Repository
public interface WorkspaceSecurityAuditEventRepository
        extends JpaRepository<WorkspaceSecurityAuditEventEntity, UUID>,
                JpaSpecificationExecutor<WorkspaceSecurityAuditEventEntity> {

    /**
     * Keyset batch for one workspace ordered {@code created_at DESC, id DESC}. Uses JPA Criteria so optional
     * null parameters are omitted rather than sent as untyped {@code (? IS NULL)} bind variables on PostgreSQL.
     * UUID comparison in PostgreSQL and H2 is unsigned 128-bit order, matching the Java merge comparator.
     */
    default List<WorkspaceSecurityAuditEventEntity> findAuditBatch(
            UUID workspaceId,
            boolean actorFilter,
            UUID actorId,
            boolean deletedActor,
            String action,
            Instant fromTime,
            Instant toTime,
            Instant cutoff,
            Instant beforeOccurredAt,
            UUID beforeLocalId,
            Pageable pageable) {
        Specification<WorkspaceSecurityAuditEventEntity> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("workspaceId"), workspaceId));
            predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), cutoff));
            if (fromTime != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), fromTime));
            }
            if (toTime != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), toTime));
            }
            if (action != null) {
                predicates.add(cb.equal(root.get("action"), action));
            }
            if (actorFilter) {
                if (deletedActor) {
                    predicates.add(cb.equal(root.get("actorKind"), "DELETED_USER"));
                } else {
                    predicates.add(cb.equal(root.get("actorId"), actorId));
                }
            }
            if (beforeOccurredAt != null && beforeLocalId != null) {
                predicates.add(cb.or(
                        cb.lessThan(root.get("createdAt"), beforeOccurredAt),
                        cb.and(
                                cb.equal(root.get("createdAt"), beforeOccurredAt),
                                cb.lessThan(root.get("id"), beforeLocalId))));
            }
            return cb.and(predicates.toArray(Predicate[]::new));
        };
        int pageSize = pageable == null || !pageable.isPaged() ? 500 : pageable.getPageSize();
        Sort sort = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        return findAll(spec, PageRequest.of(0, pageSize, sort)).getContent();
    }

    String ACCOUNT_REFERENCE_FILTER = """
            WHERE e.actorId = :userId
               OR e.subjectId = :userId
               OR (e.resourceType = 'MEMBER' AND e.resourceId = :userId)
            """;

    @Query("SELECT DISTINCT e.workspaceId FROM WorkspaceSecurityAuditEventEntity e " + ACCOUNT_REFERENCE_FILTER)
    List<UUID> findWorkspaceIdsForAnonymization(@Param("userId") UUID userId);

    @Query("SELECT e.id FROM WorkspaceSecurityAuditEventEntity e " + ACCOUNT_REFERENCE_FILTER + "ORDER BY e.id ASC")
    List<UUID> findIdsForAnonymization(@Param("userId") UUID userId);

    @Modifying(clearAutomatically = false, flushAutomatically = false)
    @Query("""
            UPDATE WorkspaceSecurityAuditEventEntity e
            SET e.actorId = CASE WHEN e.actorId = :userId THEN :deletedUserId ELSE e.actorId END,
                e.subjectId = CASE WHEN e.subjectId = :userId THEN :deletedUserId ELSE e.subjectId END,
                e.resourceId = CASE WHEN e.resourceType = 'MEMBER' AND e.resourceId = :userId THEN :deletedUserId ELSE e.resourceId END,
                e.actorKind = CASE WHEN e.actorId = :userId THEN 'DELETED_USER' ELSE e.actorKind END
            WHERE e.id = :id
            """)
    int anonymizeRow(
            @Param("id") UUID id,
            @Param("userId") UUID userId,
            @Param("deletedUserId") UUID deletedUserId);

    /**
     * Synchronously anonymizes actor/subject references to a deleted user, updating rows in {@code id ASC} order
     * (lock order 7 in the global hierarchy). Callers run inside the account-deletion transaction.
     */
    @Transactional
    default int anonymizeActorAndSubject(UUID userId, UUID deletedUserId) {
        int updated = 0;
        for (UUID id : findIdsForAnonymization(userId)) {
            updated += anonymizeRow(id, userId, deletedUserId);
        }
        return updated;
    }

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM WorkspaceSecurityAuditEventEntity e WHERE e.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM WorkspaceSecurityAuditEventEntity e WHERE e.workspaceId IN :workspaceIds")
    int deleteByWorkspaceIdIn(@Param("workspaceIds") Collection<UUID> workspaceIds);
}
