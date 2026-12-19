package io.devflow.auth.internal.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Configuration properties for JWT authentication in DevFlow.
 * Bound to prefix {@code devflow.jwt}.
 */
@Component
@ConfigurationProperties(prefix = "devflow.jwt")
public class JwtProperties {

    /**
     * Secret key for signing HMAC-SHA256 (HS256) tokens.
     * Must be configured via 'devflow.jwt.secret' or JWT_SECRET environment variable.
     */
    private String secret;

    /**
     * Access token expiration in milliseconds (default: 3600000 ms = 1 hour).
     */
    private long accessTokenExpirationMs = 3600000L;

    /**
     * Refresh token expiration in milliseconds (default: 604800000 ms = 7 days).
     */
    private long refreshTokenExpirationMs = 604800000L;

    /**
     * Grace period after a refresh token's first use during which a retry returns a sibling pair
     * instead of revoking the family (covers lost responses and duplicated-tab hand-off).
     */
    private Duration refreshReuseGrace = Duration.ofSeconds(30);

    /**
     * Issuer claim value included in generated tokens.
     */
    private String issuer = "devflow";

    public JwtProperties() {
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getAccessTokenExpirationMs() {
        return accessTokenExpirationMs;
    }

    public void setAccessTokenExpirationMs(long accessTokenExpirationMs) {
        this.accessTokenExpirationMs = accessTokenExpirationMs;
    }

    public long getRefreshTokenExpirationMs() {
        return refreshTokenExpirationMs;
    }

    public void setRefreshTokenExpirationMs(long refreshTokenExpirationMs) {
        this.refreshTokenExpirationMs = refreshTokenExpirationMs;
    }

    public Duration getRefreshReuseGrace() {
        return refreshReuseGrace;
    }

    public void setRefreshReuseGrace(Duration refreshReuseGrace) {
        this.refreshReuseGrace = refreshReuseGrace;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }
}
