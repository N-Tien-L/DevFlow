package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.UserIdentityEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for {@link UserIdentityEntity} (T-049).
 */
@Repository
public interface UserIdentityRepository extends JpaRepository<UserIdentityEntity, UUID> {

    @Query("SELECT i FROM UserIdentityEntity i JOIN FETCH i.user "
            + "WHERE i.provider = :provider AND i.providerUserId = :providerUserId")
    Optional<UserIdentityEntity> findByProviderAndProviderUserId(@Param("provider") IdentityProvider provider,
                                                                 @Param("providerUserId") String providerUserId);

    @Query("SELECT i FROM UserIdentityEntity i WHERE i.user.id = :userId AND i.provider = :provider")
    Optional<UserIdentityEntity> findByUserIdAndProvider(@Param("userId") UUID userId,
                                                         @Param("provider") IdentityProvider provider);

    @Query("SELECT i.user.id FROM UserIdentityEntity i "
            + "WHERE i.provider = :provider AND i.providerUserId = :providerUserId")
    Optional<UUID> findUserIdByProviderAndProviderUserId(@Param("provider") IdentityProvider provider,
                                                         @Param("providerUserId") String providerUserId);

    /**
     * Whether the user's identity for the provider has the given (normalised) email in its verified snapshot.
     */
    @Query("SELECT COUNT(i) > 0 FROM UserIdentityEntity i JOIN i.emails e "
            + "WHERE i.user.id = :userId AND i.provider = :provider AND e = :email")
    boolean hasVerifiedEmail(@Param("userId") UUID userId, @Param("provider") IdentityProvider provider,
                             @Param("email") String email);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM UserIdentityEntity i WHERE i.id = :id")
    int deleteIdentity(@Param("id") UUID id);
}
