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
 * An in-flight OAuth authorization request (T-049, design D2). Single use and short lived. Only SHA-256 digests
 * of {@code state} and of the browser-binding nonce are stored. The PKCE verifier is kept until the flow is
 * consumed, because GitHub needs it at code exchange.
 */
@Entity
@Table(name = "oauth_flows")
public class OAuthFlowEntity extends BaseEntity {

    @Column(name = "state_hash", nullable = false, unique = true, length = 64)
    private String stateHash;

    @Column(name = "binding_hash", nullable = false, length = 64)
    private String bindingHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "intent", nullable = false, length = 16)
    private OAuthIntent intent;

    /** Null for {@link OAuthIntent#LOGIN}; the signed-in user for LINK and REAUTH. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id")
    @OnDelete(action = OnDeleteAction.CASCADE)
    private UserEntity user;

    @Column(name = "code_verifier", nullable = false, length = 128)
    private String codeVerifier;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "family_id")
    private UUID familyId;

    @Column(name = "session_token_version")
    private Integer sessionTokenVersion;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    protected OAuthFlowEntity() {
        // Required by JPA
    }

    public OAuthFlowEntity(String stateHash, String bindingHash, OAuthIntent intent, UserEntity user,
                           String codeVerifier, Instant expiresAt) {
        this(stateHash, bindingHash, intent, user, codeVerifier, expiresAt, null);
    }

    public OAuthFlowEntity(String stateHash, String bindingHash, OAuthIntent intent, UserEntity user,
                           String codeVerifier, Instant expiresAt, UUID familyId) {
        if ((intent == OAuthIntent.MFA_ENROLLMENT) != (familyId != null)) {
            throw new IllegalArgumentException("Only MFA enrollment flows must bind a family");
        }
        this.familyId = familyId;
        this.sessionTokenVersion = familyId == null ? null : user.getTokenVersion();
        if ((intent == OAuthIntent.LOGIN) != (user == null)) {
            throw new IllegalArgumentException("LOGIN flows have no user; LINK and REAUTH flows need one");
        }
        this.stateHash = stateHash;
        this.bindingHash = bindingHash;
        this.intent = intent;
        this.user = user;
        this.codeVerifier = codeVerifier;
        this.expiresAt = expiresAt;
    }

    public String getStateHash() {
        return stateHash;
    }

    public String getBindingHash() {
        return bindingHash;
    }

    public OAuthIntent getIntent() {
        return intent;
    }

    public UserEntity getUser() {
        return user;
    }

    public String getCodeVerifier() {
        return codeVerifier;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getConsumedAt() {
        return consumedAt;
    }

    public UUID getFamilyId() {
        return familyId;
    }

    public Integer getSessionTokenVersion() {
        return sessionTokenVersion;
    }
}
