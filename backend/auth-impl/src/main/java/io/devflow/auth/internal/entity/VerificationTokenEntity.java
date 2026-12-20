package io.devflow.auth.internal.entity;

import io.devflow.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * JPA entity for a single-use, expiring verification token.
 * Only the SHA-256 hex digest is persisted; the raw token is delivered to the user by email.
 */
@Entity
@Table(name = "verification_tokens")
public class VerificationTokenEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private UserEntity user;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 32)
    private VerificationTokenType type;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "family_id")
    private UUID familyId;

    @Column(name = "session_token_version")
    private Integer sessionTokenVersion;

    @Column(name = "used_at")
    private Instant usedAt;

    protected VerificationTokenEntity() {
        // Required by JPA
    }

    public VerificationTokenEntity(UserEntity user, String tokenHash, VerificationTokenType type, Instant expiresAt) {
        this(user, tokenHash, type, expiresAt, null);
    }

    public VerificationTokenEntity(UserEntity user, String tokenHash, VerificationTokenType type,
                                   Instant expiresAt, UUID familyId) {
        if ((type == VerificationTokenType.OAUTH_MFA_ENROLLMENT) != (familyId != null)) {
            throw new IllegalArgumentException("Only MFA enrollment proofs must bind a family");
        }
        this.familyId = familyId;
        this.sessionTokenVersion = familyId == null ? null : user.getTokenVersion();
        this.user = user;
        this.tokenHash = tokenHash;
        this.type = type;
        this.expiresAt = expiresAt;
    }

    public UserEntity getUser() {
        return user;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public VerificationTokenType getType() {
        return type;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public boolean isUsed() {
        return usedAt != null;
    }

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    public UUID getFamilyId() {
        return familyId;
    }

    public Integer getSessionTokenVersion() {
        return sessionTokenVersion;
    }
}
