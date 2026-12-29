package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.OAuthFlowEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link OAuthFlowEntity} (T-049).
 */
@Repository
public interface OAuthFlowRepository extends JpaRepository<OAuthFlowEntity, UUID> {

    @Query("SELECT f FROM OAuthFlowEntity f LEFT JOIN FETCH f.user WHERE f.stateHash = :stateHash")
    Optional<OAuthFlowEntity> findByStateHash(@Param("stateHash") String stateHash);

    /**
     * Atomically consumes a live flow and forgets its PKCE verifier. Returns 0 when the flow was already consumed
     * or has expired, so a replayed or concurrent callback is refused.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE OAuthFlowEntity f SET f.consumedAt = :now, f.codeVerifier = '-', f.updatedAt = :now "
            + "WHERE f.id = :id AND f.consumedAt IS NULL AND f.expiresAt > :now")
    int consume(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * Purges flows that expired or were consumed before the cutoff.
     */
    @Modifying
    @Query("DELETE FROM OAuthFlowEntity f WHERE f.expiresAt < :cutoff OR f.consumedAt < :cutoff")
    int deleteStaleFlows(@Param("cutoff") Instant cutoff);
}
