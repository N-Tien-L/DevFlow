package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.OAuthMobileCompletionEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Spring Data JPA repository for {@link OAuthMobileCompletionEntity} (M-022). */
@Repository
public interface OAuthMobileCompletionRepository extends JpaRepository<OAuthMobileCompletionEntity, UUID> {

    @Query("SELECT c FROM OAuthMobileCompletionEntity c "
            + "WHERE c.completionHash = :hash AND c.user.id = :userId AND c.expiresAt > :now")
    Optional<OAuthMobileCompletionEntity> findLive(@Param("hash") String hash, @Param("userId") UUID userId,
                                                   @Param("now") Instant now);

    /** Spends a completion. Returns 0 when a concurrent request already spent it. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM OAuthMobileCompletionEntity c WHERE c.id = :id")
    int spend(@Param("id") UUID id);

    @Modifying
    @Query("DELETE FROM OAuthMobileCompletionEntity c WHERE c.expiresAt < :cutoff")
    int deleteExpired(@Param("cutoff") Instant cutoff);
}
