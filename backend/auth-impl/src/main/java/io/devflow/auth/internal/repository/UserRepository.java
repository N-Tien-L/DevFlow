package io.devflow.auth.internal.repository;

import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.UserStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spring Data JPA repository for {@link UserEntity}.
 */
@Repository
public interface UserRepository extends JpaRepository<UserEntity, UUID> {

    Optional<UserEntity> findByEmail(String email);

    // End the lookup before BCrypt. A scalar snapshot keeps the persistence context
    // free of a stale user when the issuance transaction locks and reloads it.
    @Transactional(readOnly = true)
    Optional<LoginSnapshot> findLoginSnapshotByEmail(String email);

    @Transactional(readOnly = true)
    Optional<LoginSnapshot> findLoginSnapshotById(UUID id);

    record LoginSnapshot(UUID id, String passwordHash, UserStatus status, int tokenVersion) {
        public boolean isActive() {
            return status == UserStatus.ACTIVE;
        }

        @Override
        public String toString() {
            return "LoginSnapshot[redacted]";
        }
    }

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserEntity u WHERE u.email = :email")
    Optional<UserEntity> findByEmailForUpdate(@Param("email") String email);

    boolean existsByEmail(String email);

    List<UserEntity> findAllByEmailIn(Collection<String> emails);

    /**
     * The user's current token version; empty when the user does not exist.
     */
    @Query("SELECT u.tokenVersion FROM UserEntity u WHERE u.id = :id")
    Optional<Integer> findTokenVersion(@Param("id") UUID id);

    /**
     * Loads a user with a row lock, serialising that user's concurrent workspace creations so the
     * per-user workspace quota cannot be raced.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM UserEntity u WHERE u.id = :id")
    Optional<UserEntity> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Erases one account. Memberships, verification tokens and personal access tokens go with it through
     * {@code ON DELETE CASCADE}; invitation inviter/acceptor references are set to NULL.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM UserEntity u WHERE u.id = :id")
    int deleteAccount(@Param("id") UUID id);

    /**
     * Erases an account only while it is still unverified (T-049: a GitHub sign-in replacing a never-verified
     * sign-up). Deletes nothing if the account was verified in the meantime.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM UserEntity u WHERE u.id = :id "
            + "AND u.status = io.devflow.auth.internal.entity.UserStatus.PENDING_VERIFICATION")
    int deletePendingAccount(@Param("id") UUID id);

    /**
     * Removes abandoned sign-ups (accounts never verified before the cutoff).
     * Their verification tokens are removed by the {@code ON DELETE CASCADE} foreign key.
     */
    @Modifying
    @Query("DELETE FROM UserEntity u WHERE u.status = :status AND u.createdAt < :cutoff")
    int deleteByStatusAndCreatedAtBefore(@Param("status") UserStatus status, @Param("cutoff") Instant cutoff);
}
