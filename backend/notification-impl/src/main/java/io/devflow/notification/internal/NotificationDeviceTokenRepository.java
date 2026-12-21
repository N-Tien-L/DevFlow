package io.devflow.notification.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface NotificationDeviceTokenRepository extends JpaRepository<NotificationDeviceTokenEntity, UUID> {

    Optional<NotificationDeviceTokenEntity> findByUserIdAndToken(UUID userId, String token);

    List<NotificationDeviceTokenEntity> findAllByUserIdAndRevokedAtIsNullOrderByLastSeenAtDescIdDesc(UUID userId);

    List<NotificationDeviceTokenEntity> findAllByUserIdAndRevokedAtIsNullOrderByLastSeenAtAscCreatedAtAscIdAsc(
            UUID userId);

    @Query("""
            SELECT d.token FROM NotificationDeviceTokenEntity d
            WHERE d.userId = :userId AND d.revokedAt IS NULL
            ORDER BY d.lastSeenAt DESC, d.id DESC
            """)
    List<String> findActiveTokensByUserId(@Param("userId") UUID userId);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE NotificationDeviceTokenEntity d
            SET d.revokedAt = :now
            WHERE d.token = :token AND d.userId <> :userId AND d.revokedAt IS NULL
            """)
    int revokeOtherUsersByToken(@Param("token") String token, @Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE NotificationDeviceTokenEntity d
            SET d.revokedAt = :now
            WHERE d.token = :token AND d.revokedAt IS NULL
            """)
    int revokeActiveByToken(@Param("token") String token, @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE NotificationDeviceTokenEntity d
            SET d.revokedAt = :now
            WHERE d.id = :id AND d.userId = :userId AND d.revokedAt IS NULL
            """)
    int revokeOwned(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now);
}
