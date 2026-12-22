package io.devflow.auth.internal.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

/**
 * Service component responsible for generating, validating, and extracting claims
 * from JSON Web Tokens (JWT) using HMAC-SHA256 (HS256).
 */
@Component
public class JwtTokenProvider {
    public UUID getSessionIdFromToken(String token) {
        return sessionId(getClaims(token));
    }


    /** Claim carrying the user's token version; see {@code UserEntity#getTokenVersion()}. */
    public static final String TOKEN_VERSION_CLAIM = "tv";

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);

    private final JwtProperties jwtProperties;

    public JwtTokenProvider(JwtProperties jwtProperties) {
        this.jwtProperties = jwtProperties;
    }

    @PostConstruct
    public void validateConfiguration() {
        String secret = jwtProperties.getSecret();
        if (secret == null || secret.trim().isEmpty()) {
            throw new IllegalStateException(
                    "JWT secret key is not configured. Please define 'devflow.jwt.secret' in application.yml or set JWT_SECRET environment variable.");
        }
    }

    /**
     * Generates a short-lived access token for an authenticated user.
     *
     * @param userId user UUID
     * @param email  user email
     * @return signed JWT string
     */
    public String generateAccessToken(UUID userId, String email) {
        return generateAccessToken(userId, email, 0);
    }

    /**
     * Generates an access token bound to the user's current token version.
     */
    public String generateAccessToken(UUID userId, String email, int tokenVersion) {
        return generateToken(userId, email, jwtProperties.getAccessTokenExpirationMs(), "access", tokenVersion);
    }

    public String generateAccessToken(UUID userId, String email, int tokenVersion, UUID familyId) {
        Instant now = Instant.now();
        return sign(userId, email, "access", tokenVersion, null, familyId,
                now, now.plusMillis(jwtProperties.getAccessTokenExpirationMs()));
    }

    static UUID sessionId(Claims claims) {
        Object sid = claims.get("sid");
        if (sid == null) {
            return null;
        }
        if (sid instanceof String id) {
            UUID parsed = UUID.fromString(id);
            if (parsed.toString().equalsIgnoreCase(id)) {
                return parsed;
            }
        }
        throw new IllegalArgumentException("Invalid session claim");
    }

    /**
     * Generates a long-lived refresh token for an authenticated user.
     *
     * @param userId user UUID
     * @param email  user email
     * @return signed JWT string
     */
    public String generateRefreshToken(UUID userId, String email) {
        return generateRefreshToken(userId, email, 0);
    }

    /**
     * Generates a refresh token bound to the user's current token version and a specific {@code jti}.
     */
    public String generateRefreshToken(UUID userId, String email, int tokenVersion) {
        return generateRefreshToken(userId, email, tokenVersion, UUID.randomUUID());
    }

    /**
     * Generates a refresh token bound to the user's current token version with the given {@code jti}.
     */
    public String generateRefreshToken(UUID userId, String email, int tokenVersion, UUID jti) {
        return generateToken(userId, email, jwtProperties.getRefreshTokenExpirationMs(), "refresh", tokenVersion, jti);
    }

    /**
     * Generates a token with specified expiration duration and token type claim.
     */
    public String generateToken(UUID userId, String email, long expirationMs, String tokenType) {
        return generateToken(userId, email, expirationMs, tokenType, 0);
    }

    /**
     * Generates a token with specified expiration, token type and token version claims.
     */
    public String generateToken(UUID userId, String email, long expirationMs, String tokenType, int tokenVersion) {
        return generateToken(userId, email, expirationMs, tokenType, tokenVersion, null);
    }

    /**
     * Generates a token with specified expiration, token type, token version and optional {@code jti} claim.
     */
    public String generateToken(UUID userId, String email, long expirationMs, String tokenType, int tokenVersion,
                                UUID jti) {
        Instant now = Instant.now();
        return sign(userId, email, tokenType, tokenVersion, jti, null, now, now.plusMillis(expirationMs));
    }

    public String generateRefreshToken(UUID userId, String email, int tokenVersion, UUID jti,
                                       Instant issuedAt, Instant expiresAt) {
        return sign(userId, email, "refresh", tokenVersion, jti, null, issuedAt, expiresAt);
    }

    private String sign(UUID userId, String email, String tokenType, int tokenVersion, UUID jti, UUID familyId,
                        Instant now, Instant expiry) {

        var builder = Jwts.builder()
                .subject(userId.toString())
                .claim("email", email)
                .claim("type", tokenType)
                .claim(TOKEN_VERSION_CLAIM, tokenVersion)
                .issuer(jwtProperties.getIssuer())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry));
        if (jti != null) {
            builder.id(jti.toString());
        }
        if (familyId != null) {
            builder.claim("sid", familyId.toString());
        }
        return builder.signWith(getSigningKey()).compact();
    }

    public record RefreshClaims(UUID userId, UUID jti, int version) {}

    public RefreshClaims parseRefresh(String token) {
        try {
            Claims claims = getClaims(token);
            if (!"refresh".equals(claims.get("type")) || claims.getExpiration() == null
                    || claims.getSubject() == null || claims.getId() == null) return null;
            UUID id = UUID.fromString(claims.getId());
            if (!id.toString().equalsIgnoreCase(claims.getId())) return null;
            return new RefreshClaims(UUID.fromString(claims.getSubject()), id, tokenVersion(claims));
        } catch (JwtException | IllegalArgumentException invalid) {
            return null;
        }
    }

    /**
     * Validates whether the given JWT token has a valid signature and has not expired.
     *
     * @param token JWT string
     * @return true if valid, false otherwise
     */
    public boolean validateToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("Invalid JWT token: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Parses and returns the claims payload from a signed JWT.
     *
     * @param token JWT string
     * @return claims payload
     */
    public Claims getClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * Extracts the user UUID from the token subject.
     */
    public UUID getUserIdFromToken(String token) {
        Claims claims = getClaims(token);
        return UUID.fromString(claims.getSubject());
    }

    /**
     * Extracts the user email claim from the token.
     */
    public String getEmailFromToken(String token) {
        Claims claims = getClaims(token);
        return claims.get("email", String.class);
    }

    /**
     * Extracts the token type claim (e.g. "access" or "refresh").
     */
    public String getTokenTypeFromToken(String token) {
        Claims claims = getClaims(token);
        return claims.get("type", String.class);
    }

    /**
     * Extracts the token version claim ({@code tv}); 0 for tokens issued before versioning.
     */
    public int getTokenVersionFromToken(String token) {
        return tokenVersion(getClaims(token));
    }

    /**
     * Extracts the JWT ID ({@code jti}) as a UUID, or {@code null} when absent or malformed.
     */
    public UUID getTokenIdFromToken(String token) {
        String jti = getClaims(token).getId();
        if (jti == null || jti.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(jti);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Token version claim of a parsed token; tokens issued before versioning count as version 0.
     */
    public static int tokenVersion(Claims claims) {
        Number version = claims.get(TOKEN_VERSION_CLAIM, Number.class);
        return version == null ? 0 : version.intValue();
    }

    /** Returns the configured issuer without exposing the signing key. */
    public String getIssuer() {
        return jwtProperties.getIssuer();
    }

    private SecretKey getSigningKey() {
        String secret = jwtProperties.getSecret();
        if (secret == null || secret.trim().isEmpty()) {
            throw new IllegalStateException(
                    "JWT secret key is not configured. Please define 'devflow.jwt.secret' in application.yml or set JWT_SECRET environment variable.");
        }
        byte[] keyBytes;
        try {
            keyBytes = Decoders.BASE64.decode(secret);
            if (keyBytes.length < 32) {
                keyBytes = secret.getBytes(StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        }

        if (keyBytes.length < 32) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                keyBytes = md.digest(keyBytes);
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 algorithm not available", ex);
            }
        }

        return Keys.hmacShaKeyFor(keyBytes);
    }
}
