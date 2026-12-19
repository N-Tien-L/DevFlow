package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.RefreshTokenEntity;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link RefreshTokenEntity}.
 */
@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshTokenEntity, UUID> {

    Optional<RefreshTokenEntity> findByIdAndUser_Id(UUID id, UUID userId);

    /**
     * Atomically marks an unused, unrevoked refresh token belonging to {@code userId} as used.
     * Returns 0 when already used, revoked, unknown, or owned by a different user.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.usedAt = :now "
            + "WHERE t.id = :id AND t.user.id = :userId AND t.usedAt IS NULL AND t.revokedAt IS NULL")
    int markUsed(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now);

    /**
     * Revokes every unrevoked refresh token in the family (triggered on reuse detection).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revokedAt = :now "
            + "WHERE t.familyId = :familyId AND t.revokedAt IS NULL")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

    /**
     * Deletes only expired rows; used but unexpired rows stay so reuse can still be detected.
     */
    @Modifying
    @Query("DELETE FROM RefreshTokenEntity t WHERE t.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
