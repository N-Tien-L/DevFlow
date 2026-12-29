package io.devflow.auth.internal.oauth;

import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.VerificationTokenEntity;
import io.devflow.auth.internal.entity.VerificationTokenType;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single-use, short-lived grants stored in {@code verification_tokens} as SHA-256 digests (T-049, design D3):
 * the handoff code the SPA trades for DevFlow JWTs, and the GitHub re-authentication grant for account deletion.
 */
@Service
public class OAuthGrantService {

    private static final int MAX_RAW_LENGTH = 128;

    private final VerificationTokenRepository tokenRepository;
    private final VerificationTokenGenerator generator;
    private final GitHubOAuthProperties properties;
    private final Clock clock;

    public OAuthGrantService(VerificationTokenRepository tokenRepository, VerificationTokenGenerator generator,
                             GitHubOAuthProperties properties, Clock clock) {
        this.tokenRepository = tokenRepository;
        this.generator = generator;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Issues a handoff code bound to a browser: only {@code SHA-256(code + "." + binding)} is stored, and the binding
     * nonce goes into an HttpOnly cookie on the callback response. A handoff link opened in another browser (login
     * CSRF / session swap) therefore cannot be exchanged. Joins the caller's transaction; returns the raw code.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String issueHandoff(UserEntity user, String binding) {
        String raw = generator.generateRawToken();
        tokenRepository.save(new VerificationTokenEntity(user, generator.hash(bound(raw, binding)),
                VerificationTokenType.OAUTH_HANDOFF, clock.instant().plus(properties.getHandoffTtl())));
        return raw;
    }

    /**
     * Issues a mobile PKCE handoff code using {@link VerificationTokenType#OAUTH_MOBILE_HANDOFF} so it can never be
     * exchanged at the cookie-bound web {@code /oauth/exchange} endpoint.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String issueMobileHandoff(UserEntity user, String pkceCodeChallenge) {
        String raw = generator.generateRawToken();
        tokenRepository.save(new VerificationTokenEntity(user, generator.hash(bound(raw, pkceCodeChallenge)),
                VerificationTokenType.OAUTH_MOBILE_HANDOFF, clock.instant().plus(properties.getHandoffTtl())));
        return raw;
    }

    /** Issues a re-authentication grant; joins the caller's transaction. Returns the raw grant (never stored). */
    @Transactional(propagation = Propagation.MANDATORY)
    public String issueReauth(UserEntity user) {
        return issue(user, VerificationTokenType.OAUTH_REAUTH, properties.getReauthTtl());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String issueMfaEnrollmentProof(UserEntity owner, UUID family) {
        String raw = generator.generateRawToken();
        tokenRepository.save(new VerificationTokenEntity(owner, generator.hash(raw),
                VerificationTokenType.OAUTH_MFA_ENROLLMENT, clock.instant().plus(properties.getReauthTtl()), family));
        return raw;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consumeMfaEnrollmentProof(String raw, UUID owner, UUID family, int version) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) {
            return false;
        }
        Instant now = clock.instant();
        return tokenRepository.findByTokenHash(generator.hash(raw))
                .filter(token -> token.getType() == VerificationTokenType.OAUTH_MFA_ENROLLMENT)
                .filter(token -> token.getUser().getId().equals(owner) && family.equals(token.getFamilyId())
                        && Integer.valueOf(version).equals(token.getSessionTokenVersion()))
                .filter(token -> !token.isUsed() && !token.isExpired(now))
                .filter(token -> tokenRepository.markUsed(token.getId(), now) == 1)
                .isPresent();
    }

    /** Resolves the browser- or PKCE-bound candidate without holding a credential row lock. */
    @Transactional(readOnly = true)
    public Optional<UUID> findHandoffOwner(String rawCode, String binding, boolean mobile) {
        if (!isUsableHandoffInput(rawCode, binding)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        return tokenRepository.findByTokenHash(generator.hash(bound(rawCode, binding)))
                .filter(token -> token.getType() == handoffType(mobile))
                .filter(token -> !token.isUsed() && !token.isExpired(now))
                .map(token -> token.getUser().getId());
    }

    /** Rechecks and consumes the handoff after the caller locks its owner. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consumeHandoff(String rawCode, String binding, UUID owner, boolean mobile) {
        return isUsableHandoffInput(rawCode, binding)
                && consume(bound(rawCode, binding), handoffType(mobile), owner).isPresent();
    }

    private static boolean isUsableHandoffInput(String rawCode, String binding) {
        return rawCode != null && !rawCode.isBlank() && rawCode.length() <= MAX_RAW_LENGTH
                && binding != null && !binding.isBlank() && binding.length() <= MAX_RAW_LENGTH;
    }

    private static VerificationTokenType handoffType(boolean mobile) {
        return mobile ? VerificationTokenType.OAUTH_MOBILE_HANDOFF : VerificationTokenType.OAUTH_HANDOFF;
    }

    private static String bound(String raw, String binding) {
        return raw + "." + binding;
    }

    /**
     * Consumes a re-authentication grant once, only for {@code userId}. Joins the caller's transaction, so a refused
     * deletion rolls the consumption back. Empty when malformed, unknown, foreign, used or expired.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consumeReauth(String rawGrant, UUID userId) {
        return consume(rawGrant, VerificationTokenType.OAUTH_REAUTH, userId).isPresent();
    }

    private String issue(UserEntity user, VerificationTokenType type, Duration ttl) {
        String raw = generator.generateRawToken();
        tokenRepository.save(new VerificationTokenEntity(user, generator.hash(raw), type, clock.instant().plus(ttl)));
        return raw;
    }

    private Optional<UserEntity> consume(String raw, VerificationTokenType type, UUID expectedUserId) {
        if (raw == null || raw.isBlank() || raw.length() > 2 * MAX_RAW_LENGTH + 1) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        String expectedHash = generator.hash(raw);
        Optional<VerificationTokenEntity> found = tokenRepository.findByTokenHash(expectedHash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        VerificationTokenEntity token = found.get();
        if (!MessageDigest.isEqual(token.getTokenHash().getBytes(StandardCharsets.US_ASCII),
                expectedHash.getBytes(StandardCharsets.US_ASCII))
                || token.getType() != type || token.isUsed() || token.isExpired(now)
                || (expectedUserId != null && !expectedUserId.equals(token.getUser().getId()))) {
            return Optional.empty();
        }
        UserEntity user = token.getUser();
        if (tokenRepository.markUsed(token.getId(), now) != 1) {
            return Optional.empty();
        }
        return Optional.of(user);
    }
}
