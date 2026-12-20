package io.devflow.auth.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * Tracks issued refresh tokens by their JWT {@code jti} for single-use rotation and family revocation.
 * Raw tokens are never persisted.
 */
@Entity
@Table(name = "refresh_tokens")
public class RefreshTokenEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "family_id", nullable = false, updatable = false)
    private UUID familyId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private UserEntity user;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "session_token_version", updatable = false)
    private Integer sessionTokenVersion;

    @Column(name = "family_started_at", nullable = false, updatable = false)
    private Instant familyStartedAt;

    @Column(name = "device_label", length = 80, updatable = false)
    private String deviceLabel;

    protected RefreshTokenEntity() {
        // Required by JPA
    }

    public RefreshTokenEntity(UUID id, UUID familyId, UserEntity user, Instant expiresAt, Instant createdAt) {
        this(id, familyId, user, expiresAt, createdAt, null, createdAt, null);
    }

    public RefreshTokenEntity(UUID id, UUID familyId, UserEntity user, Instant expiresAt, Instant createdAt,
                              Integer sessionTokenVersion, Instant familyStartedAt, String deviceLabel) {
        this.id = id;
        this.familyId = familyId;
        this.user = user;
        this.expiresAt = expiresAt;
        this.createdAt = createdAt;
        this.sessionTokenVersion = sessionTokenVersion;
        this.familyStartedAt = familyStartedAt;
        this.deviceLabel = deviceLabel;
    }

    public UUID getId() {
        return id;
    }

    public UUID getFamilyId() {
        return familyId;
    }

    public UserEntity getUser() {
        return user;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public boolean wasIssuedAtVersion(int version) {
        return sessionTokenVersion == null ? version == 0 : sessionTokenVersion == version;
    }

    public Instant getFamilyStartedAt() {
        return familyStartedAt;
    }

    public String getDeviceLabel() {
        return deviceLabel;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
