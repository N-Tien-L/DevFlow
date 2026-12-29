package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.RefreshTokenEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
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

    interface FamilySummary {
        UUID getFamilyId();
        Instant getStartedAt();
        Instant getLastIssuedAt();
        String getDeviceLabel();
    }

    // Group all eligible rows for each family and require at least one token that can be used now.
    @Query("""
            SELECT t.familyId AS familyId, MIN(t.familyStartedAt) AS startedAt,
                   MAX(t.createdAt) AS lastIssuedAt, MAX(t.deviceLabel) AS deviceLabel
            FROM RefreshTokenEntity t
            WHERE t.user.id = :owner AND t.user.tokenVersion = :version
              AND t.user.status = io.devflow.auth.internal.entity.UserStatus.ACTIVE
              AND (t.sessionTokenVersion = :version OR (:version = 0 AND t.sessionTokenVersion IS NULL))
              AND t.revokedAt IS NULL AND t.expiresAt > :now
            GROUP BY t.familyId
            HAVING SUM(CASE WHEN t.usedAt IS NULL OR t.usedAt >= :graceStart THEN 1 ELSE 0 END) > 0
               AND (:firstPage = TRUE OR MAX(t.createdAt) < :before
                    OR (MAX(t.createdAt) = :before AND t.familyId < :beforeFamily))
            ORDER BY MAX(t.createdAt) DESC, t.familyId DESC
            """)
    List<FamilySummary> findActiveFamilies(@Param("owner") UUID owner, @Param("version") int version,
                                           @Param("now") Instant now, @Param("graceStart") Instant graceStart,
                                           @Param("firstPage") boolean firstPage, @Param("before") Instant before,
                                           @Param("beforeFamily") UUID beforeFamily,
                                           Pageable page);

    @Query("""
            SELECT CASE WHEN COUNT(t) > 0 THEN TRUE ELSE FALSE END
            FROM RefreshTokenEntity t
            WHERE t.user.id = :owner AND t.familyId = :family
              AND (t.sessionTokenVersion = :version OR (:version = 0 AND t.sessionTokenVersion IS NULL))
              AND t.revokedAt IS NULL AND t.expiresAt > :now
              AND (t.usedAt IS NULL OR t.usedAt >= :graceStart)
            """)
    boolean isActiveFamily(@Param("owner") UUID owner, @Param("family") UUID family, @Param("version") int version,
                           @Param("now") Instant now, @Param("graceStart") Instant graceStart);

    /**
     * Atomically marks an unused, unrevoked refresh token belonging to {@code userId} as used.
     * Returns 0 when already used, revoked, unknown, or owned by a different user.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.usedAt = :now "
            + "WHERE t.id = :id AND t.user.id = :userId AND t.usedAt IS NULL AND t.revokedAt IS NULL")
    int markUsed(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now);

    /**
     * Revokes every unrevoked refresh token in the owned family, including used tokens.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revokedAt = :now "
            + "WHERE t.user.id = :owner AND t.familyId = :familyId AND t.revokedAt IS NULL")
    int revokeFamily(@Param("owner") UUID owner, @Param("familyId") UUID familyId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revokedAt = :now "
            + "WHERE t.user.id = :owner AND t.revokedAt IS NULL")
    int revokeAllForUser(@Param("owner") UUID owner, @Param("now") Instant now);

    /**
     * Revokes every unrevoked refresh token owned by a user except the given session family.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RefreshTokenEntity t SET t.revokedAt = :now "
            + "WHERE t.user.id = :userId AND t.familyId <> :keepFamilyId AND t.revokedAt IS NULL")
    int revokeOthersForUser(@Param("userId") UUID userId, @Param("keepFamilyId") UUID keepFamilyId,
                            @Param("now") Instant now);

    /**
     * Deletes only expired rows; used but unexpired rows stay so reuse can still be detected.
     */
    @Modifying
    @Query("DELETE FROM RefreshTokenEntity t WHERE t.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);
}
