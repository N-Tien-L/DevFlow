package io.devflow.auth.internal.entity;

import io.devflow.common.entity.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * A verified external identity (today only GitHub) linked to a DevFlow user (T-049).
 * One identity per provider account, and at most one identity per provider for a user.
 * The provider's verified emails are a snapshot replaced on every sign-in or link, used to match invitations.
 */
@Entity
@Table(name = "user_identities", uniqueConstraints = {
        @UniqueConstraint(name = "uq_user_identities_provider_user", columnNames = {"provider", "provider_user_id"}),
        @UniqueConstraint(name = "uq_user_identities_user_provider", columnNames = {"user_id", "provider"})
})
public class UserIdentityEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private UserEntity user;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 16)
    private IdentityProvider provider;

    @Column(name = "provider_user_id", nullable = false, length = 64)
    private String providerUserId;

    @Column(name = "provider_login", length = 64)
    private String providerLogin;

    @Column(name = "linked_at", nullable = false)
    private Instant linkedAt;

    @Column(name = "last_sign_in_at")
    private Instant lastSignInAt;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "user_identity_emails", joinColumns = @JoinColumn(name = "identity_id"))
    @OnDelete(action = OnDeleteAction.CASCADE)
    @Column(name = "email", nullable = false, length = 255)
    private Set<String> emails = new LinkedHashSet<>();

    protected UserIdentityEntity() {
        // Required by JPA
    }

    public UserIdentityEntity(UserEntity user, IdentityProvider provider, String providerUserId,
                              String providerLogin, Instant linkedAt) {
        this.user = user;
        this.provider = provider;
        this.providerUserId = providerUserId;
        this.providerLogin = providerLogin;
        this.linkedAt = linkedAt;
    }

    public UserEntity getUser() {
        return user;
    }

    public IdentityProvider getProvider() {
        return provider;
    }

    public String getProviderUserId() {
        return providerUserId;
    }

    public String getProviderLogin() {
        return providerLogin;
    }

    public Instant getLinkedAt() {
        return linkedAt;
    }

    public Instant getLastSignInAt() {
        return lastSignInAt;
    }

    public Set<String> getEmails() {
        return Set.copyOf(emails);
    }

    /**
     * Records a fresh round trip with the provider: the login and the verified-email snapshot are replaced as a
     * whole.
     */
    public void refresh(String login, Collection<String> verifiedEmails, Instant signedInAt) {
        this.providerLogin = login;
        this.emails.clear();
        this.emails.addAll(verifiedEmails);
        this.lastSignInAt = signedInAt;
    }
}
