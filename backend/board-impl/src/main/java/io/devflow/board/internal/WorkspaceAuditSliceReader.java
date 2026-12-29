package io.devflow.board.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import io.devflow.board.internal.entity.BoardAuditEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.util.ArrayList;
import java.util.List;

/**
 * One page of the projected audit rows of a workspace. {@link BoardService} answers {@code findWorkspaceAuditSlice}
 * with it, and split Board the private read of the same rows.
 */
public final class WorkspaceAuditSliceReader {

    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final int timeoutMillis;

    /** @param timeoutMillis longest time for the statement; 0 leaves the limit to the caller's transaction */
    public WorkspaceAuditSliceReader(EntityManager entityManager, ObjectMapper objectMapper, int timeoutMillis) {
        this.entityManager = entityManager;
        this.objectMapper = objectMapper;
        this.timeoutMillis = timeoutMillis;
    }

    public WorkspaceAuditSlice read(WorkspaceAuditSliceQuery query) {
        BoardWorkspaceAuditProjector.RawActionKey rawAction = null;
        if (query.action() != null) {
            rawAction = BoardWorkspaceAuditProjector.toRawKey(query.action()).orElse(null);
            if (rawAction == null) {
                return WorkspaceAuditSlice.empty();
            }
        }

        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<BoardAuditEntity> cq = cb.createQuery(BoardAuditEntity.class);
        Root<BoardAuditEntity> root = cq.from(BoardAuditEntity.class);

        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(root.get("workspaceId"), query.workspaceId()));
        predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), query.cutoff()));
        if (query.from() != null) {
            predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), query.from()));
        }
        if (query.to() != null) {
            predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), query.to()));
        }
        if (query.actorId() != null) {
            predicates.add(cb.equal(root.get("actorId"), query.actorId()));
        }
        if (rawAction != null) {
            predicates.add(cb.equal(root.get("resourceType"), rawAction.resourceType()));
            predicates.add(cb.equal(root.get("action"), rawAction.action()));
            if (rawAction.commentOperation() == null) {
                predicates.add(cb.isNull(root.get("commentOperation")));
            } else {
                predicates.add(cb.equal(root.get("commentOperation"), rawAction.commentOperation()));
            }
        }
        if (query.beforeOccurredAt() != null && query.beforeLocalId() != null) {
            predicates.add(cb.or(
                    cb.lessThan(root.get("createdAt"), query.beforeOccurredAt()),
                    cb.and(
                            cb.equal(root.get("createdAt"), query.beforeOccurredAt()),
                            cb.lessThan(root.get("id"), query.beforeLocalId()))));
        }

        cq.where(predicates.toArray(Predicate[]::new));
        cq.orderBy(cb.desc(root.get("createdAt")), cb.desc(root.get("id")));

        var statement = entityManager.createQuery(cq).setMaxResults(query.limit() + 1);
        if (timeoutMillis > 0) {
            statement.setHint("jakarta.persistence.query.timeout", timeoutMillis);
        }
        List<BoardAuditEntity> rows = statement.getResultList();

        boolean hasMore = rows.size() > query.limit();
        List<BoardAuditEntity> bounded = hasMore ? rows.subList(0, query.limit()) : rows;
        List<BoardAuditProjectionItem> items = new ArrayList<>(bounded.size());
        for (BoardAuditEntity row : bounded) {
            BoardWorkspaceAuditProjector.project(row, objectMapper).ifPresent(items::add);
        }
        return new WorkspaceAuditSlice(items, hasMore);
    }
}
