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
import java.util.List;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * A GitHub identity proven by a mobile LINK or REAUTH callback, waiting for the app that started the flow to confirm
 * it (M-022). Single use, 60 seconds; only a digest of the completion code, PKCE challenge and session is stored.
 */
@Entity
@Table(name = "oauth_mobile_completions")
public class OAuthMobileCompletionEntity extends BaseEntity {

    private static final String EMAIL_SEPARATOR = "\n";

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private UserEntity user;

    @Enumerated(EnumType.STRING)
    @Column(name = "intent", nullable = false, length = 16)
    private OAuthIntent intent;

    @Column(name = "completion_hash", nullable = false, unique = true, length = 64)
    private String completionHash;

    @Column(name = "provider_user_id", nullable = false)
    private long providerUserId;

    @Column(name = "provider_login", nullable = false)
    private String providerLogin;

    @Column(name = "avatar_url", length = 2048)
    private String avatarUrl;

    @Column(name = "verified_emails", nullable = false, columnDefinition = "TEXT")
    private String verifiedEmails;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected OAuthMobileCompletionEntity() {
        // Required by JPA
    }

    public OAuthMobileCompletionEntity(UserEntity user, OAuthIntent intent, String completionHash,
                                       long providerUserId, String providerLogin, String avatarUrl,
                                       List<String> verifiedEmails, Instant expiresAt) {
        if (intent != OAuthIntent.LINK && intent != OAuthIntent.REAUTH) {
            throw new IllegalArgumentException("Only LINK and REAUTH flows are completed by the app");
        }
        this.user = user;
        this.intent = intent;
        this.completionHash = completionHash;
        this.providerUserId = providerUserId;
        this.providerLogin = providerLogin;
        this.avatarUrl = avatarUrl;
        this.verifiedEmails = String.join(EMAIL_SEPARATOR, verifiedEmails);
        this.expiresAt = expiresAt;
    }

    public OAuthIntent getIntent() {
        return intent;
    }

    public long getProviderUserId() {
        return providerUserId;
    }

    public String getProviderLogin() {
        return providerLogin;
    }

    public String getAvatarUrl() {
        return avatarUrl;
    }

    public List<String> getVerifiedEmails() {
        return verifiedEmails.isEmpty() ? List.of() : List.of(verifiedEmails.split(EMAIL_SEPARATOR));
    }
}
