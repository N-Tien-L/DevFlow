package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.WorkspaceErasureReceiptEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link WorkspaceErasureReceiptEntity}.
 */
@Repository
public interface WorkspaceErasureReceiptRepository
        extends JpaRepository<WorkspaceErasureReceiptEntity, UUID> {

    /**
     * Atomically deletes one bounded batch of expired receipts, re-checking {@code expires_at < :now} in the
     * delete statement itself so a concurrent expiry/skew cannot remove a still-valid receipt.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            DELETE FROM workspace_erasure_receipts
            WHERE expires_at < :now
              AND id IN (
                  SELECT id FROM workspace_erasure_receipts
                  WHERE expires_at < :now
                  ORDER BY expires_at ASC
                  LIMIT :batchSize
              )
            """, nativeQuery = true)
    int deleteExpiredBatch(@Param("now") Instant now, @Param("batchSize") int batchSize);
}
