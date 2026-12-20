package io.devflow.auth.internal.mfa;

import io.devflow.auth.api.MfaRequiredResponse;
import io.devflow.auth.api.MfaVerifyRequest;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.RateLimitExceededException;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MfaChallenges {

    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final Duration OWNER_WINDOW = Duration.ofMinutes(15);
    private static final int CHALLENGE_LIMIT = 5;
    private static final int OWNER_LIMIT = 10;
    private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final JdbcTemplate jdbc;
    private final VerificationTokenGenerator tokens;
    private final MfaFactors factors;
    private final MfaRecoveryCodes recoveryCodes;

    MfaChallenges(JdbcTemplate jdbc, VerificationTokenGenerator tokens, MfaFactors factors,
                  MfaRecoveryCodes recoveryCodes) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.factors = factors;
        this.recoveryCodes = recoveryCodes;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public MfaRequiredResponse issue(UUID owner, int version, Instant now) {
        factors.requireReadable(owner);
        String raw = tokens.generateRawToken();
        Instant expiry = now.plus(LIFETIME);
        jdbc.update("""
                INSERT INTO auth_mfa_challenges (id, user_id, session_token_version, challenge_hash, purpose, expires_at)
                VALUES (?, ?, ?, ?, 'SIGN_IN', ?)
                """, UUID.randomUUID(), owner, version, tokens.hash(raw), Timestamp.from(expiry));
        return MfaRequiredResponse.of(raw, expiry);
    }

    public Optional<UUID> owner(String challenge) {
        if (!CHALLENGE.matcher(challenge).matches()) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT user_id FROM auth_mfa_challenges WHERE challenge_hash = ? AND purpose = 'SIGN_IN'
                """, (row, index) -> row.getObject("user_id", UUID.class), tokens.hash(challenge)).stream().findFirst();
    }

    /** Caller holds the account lock through factor consumption and session issuance. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean verify(UUID owner, int version, MfaVerifyRequest request, Instant now) {
        Challenge attempt = jdbc.query("""
                SELECT id, attempt_count, expires_at FROM auth_mfa_challenges
                WHERE challenge_hash = ? AND user_id = ? AND session_token_version = ?
                      AND purpose = 'SIGN_IN' AND consumed_at IS NULL AND expires_at > ?
                FOR UPDATE
                """, (row, index) -> new Challenge(row.getObject("id", UUID.class), row.getInt("attempt_count"),
                row.getTimestamp("expires_at").toInstant()), tokens.hash(request.challenge()), owner, version,
                Timestamp.from(now)).stream().findFirst().orElseThrow(MfaChallenges::invalidChallenge);

        reserve(owner, attempt, now);
        boolean valid = switch (request.factor()) {
            case TOTP -> factors.tryConsumeTotp(owner, request.code(), now);
            case RECOVERY_CODE -> recoveryCodes.spend(owner, request.code(), now);
        };
        if (valid) {
            jdbc.update("UPDATE auth_mfa_challenges SET consumed_at = ? WHERE id = ?", Timestamp.from(now), attempt.id());
        }
        return valid;
    }

    private void reserve(UUID owner, Challenge challenge, Instant now) {
        Budget budget = jdbc.queryForObject("""
                SELECT count(*) AS attempts, min(attempted_at) AS oldest FROM auth_mfa_verification_attempts
                WHERE user_id = ? AND attempted_at > ?
                """, (row, index) -> new Budget(row.getInt("attempts"), row.getTimestamp("oldest")), owner,
                Timestamp.from(now.minus(OWNER_WINDOW)));

        Instant retryAt = challenge.attempts() >= CHALLENGE_LIMIT ? challenge.expiry() : now;
        if (budget.attempts() >= OWNER_LIMIT) {
            Instant ownerRetryAt = budget.oldest().toInstant().plus(OWNER_WINDOW);
            if (ownerRetryAt.isAfter(retryAt)) {
                retryAt = ownerRetryAt;
            }
        }
        if (retryAt.isAfter(now)) {
            Duration delay = Duration.between(now, retryAt);
            long retrySeconds = delay.toSeconds() + (delay.getNano() == 0 ? 0 : 1);
            throw new RateLimitExceededException("Too many multi-factor verification attempts.", retrySeconds);
        }

        jdbc.update("UPDATE auth_mfa_challenges SET attempt_count = attempt_count + 1 WHERE id = ?", challenge.id());
        jdbc.update("INSERT INTO auth_mfa_verification_attempts (user_id, attempted_at) VALUES (?, ?)",
                owner, Timestamp.from(now));
    }

    public static AuthProblemException invalidChallenge() {
        return new AuthProblemException(HttpStatus.UNAUTHORIZED, "MFA_CHALLENGE_INVALID",
                "This sign-in challenge is no longer available.");
    }

    public static AuthProblemException invalidCode() {
        return MfaProblems.invalidCode();
    }

    private record Challenge(UUID id, int attempts, Instant expiry) {}

    private record Budget(int attempts, Timestamp oldest) {}
}
