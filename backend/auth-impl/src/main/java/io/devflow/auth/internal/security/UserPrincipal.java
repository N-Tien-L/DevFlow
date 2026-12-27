package io.devflow.auth.internal.security;

import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.common.security.AuthenticatedActor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.Collections;
import java.util.Objects;
import java.util.UUID;

/**
 * Custom Spring Security {@link UserDetails} implementation representing
 * the authenticated user in DevFlow.
 */
public class UserPrincipal implements UserDetails, AuthenticatedActor {

    private final UUID id;
    private final String email;
    private final String password;
    private final int tokenVersion;
    private final UUID sessionId;
    private final Collection<? extends GrantedAuthority> authorities;

    public UserPrincipal(UUID id, String email, String password, Collection<? extends GrantedAuthority> authorities) {
        this(id, email, password, authorities, 0, null);
    }

    private UserPrincipal(UUID id, String email, String password, Collection<? extends GrantedAuthority> authorities,
                          int tokenVersion, UUID sessionId) {
        this.id = Objects.requireNonNull(id, "User ID cannot be null");
        this.email = Objects.requireNonNull(email, "Email cannot be null");
        this.password = password != null ? password : "";
        this.tokenVersion = tokenVersion;
        this.sessionId = sessionId;
        this.authorities = authorities != null ? authorities : Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER"));
    }

    public static UserPrincipal create(UUID id, String email) {
        return new UserPrincipal(id, email, "", Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER")));
    }

    public static UserPrincipal fromAccessJwt(UUID id, String email, int tokenVersion, UUID sessionId) {
        return new UserPrincipal(id, email, "", null, tokenVersion, sessionId);
    }

    public int getTokenVersion() {
        return tokenVersion;
    }

    public UUID getSessionId() {
        return sessionId;
    }

    public static UserPrincipal create(UserEntity user) {
        return new UserPrincipal(
                user.getId(),
                user.getEmail(),
                user.getPasswordHash(),
                Collections.singletonList(new SimpleGrantedAuthority("ROLE_USER")));
    }

    public UUID getId() {
        return id;
    }

    @Override
    public UUID userId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public String getPassword() {
        return password;
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        UserPrincipal that = (UserPrincipal) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return "UserPrincipal{" +
                "id=" + id +
                ", email='" + email + '\'' +
                '}';
    }
}
