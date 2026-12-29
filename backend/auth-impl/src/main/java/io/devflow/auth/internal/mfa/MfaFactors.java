package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.mfa.MfaSeedProtection.ProtectedSeed;
import io.devflow.auth.internal.mfa.MfaSeedProtection.Purpose;
import io.devflow.auth.internal.repository.MfaFactorRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MfaFactors {

    private final JdbcTemplate jdbc;
    private final MfaSeedProtection seeds;
    private final MfaFactorRepository factors;

    MfaFactors(JdbcTemplate jdbc, MfaSeedProtection seeds, MfaFactorRepository factors) {
        this.jdbc = jdbc;
        this.seeds = seeds;
        this.factors = factors;
    }

    Settings settings(UUID owner) {
        return jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM auth_mfa_factors WHERE user_id = ?) AS enabled,
                    (SELECT count(*) FROM auth_mfa_recovery_codes WHERE user_id = ? AND used_at IS NULL) AS unused_codes
                """, (row, index) -> new Settings(row.getBoolean("enabled"), row.getInt("unused_codes")), owner, owner);
    }

    public boolean enabled(UUID owner) {
        return factors.existsById(owner);
    }

    /** Caller holds the account lock and commits the replay marker with successful factor use. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void consumeTotp(UUID owner, String code, Instant now) {
        Factor factor = activeFactor(owner);
        byte[] seed = seeds.decrypt(owner, Purpose.ACTIVE, factor.seed());
        try {
            long step = MfaTotp.verify(seed, code, now, factor.lastAcceptedStep());
            ProtectedSeed current = seeds.encrypt(owner, Purpose.ACTIVE, seed);
            if (jdbc.update("""
                    UPDATE auth_mfa_factors SET last_accepted_step = ?, key_id = ?, encrypted_seed = ?
                    WHERE user_id = ? AND last_accepted_step < ?
                    """, step, current.keyId(), current.ciphertext(), owner, step) != 1) {
                throw MfaProblems.invalidCode();
            }
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    /**
     * Invalid codes are an expected result in sign-in verification. The caller commits the reserved
     * attempt without rolling back the entire transaction. Infrastructure failures still roll back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryConsumeTotp(UUID owner, String code, Instant now) {
        try {
            consumeTotp(owner, code, now);
            return true;
        } catch (AuthProblemException invalid) {
            if ("INVALID_MFA_CODE".equals(invalid.getCode())) {
                return false;
            }
            throw invalid;
        }
    }

    void requireReadable(UUID owner) {
        byte[] seed = seeds.decrypt(owner, Purpose.ACTIVE, activeFactor(owner).seed());
        Arrays.fill(seed, (byte) 0);
    }

    private Factor activeFactor(UUID owner) {
        return jdbc.query("""
                SELECT key_id, encrypted_seed, last_accepted_step FROM auth_mfa_factors WHERE user_id = ?
                """, (row, index) -> new Factor(new ProtectedSeed(row.getString("key_id"),
                row.getBytes("encrypted_seed")), row.getLong("last_accepted_step")), owner).stream().findFirst()
                .orElseThrow(MfaProblems::invalidCode);
    }

    void activate(UUID owner, byte[] seed, long step, Instant now) {
        ProtectedSeed protectedSeed = seeds.encrypt(owner, Purpose.ACTIVE, seed);
        jdbc.update("""
                INSERT INTO auth_mfa_factors (user_id, encrypted_seed, key_id, activated_at, last_accepted_step)
                VALUES (?, ?, ?, ?, ?)
                """, owner, protectedSeed.ciphertext(), protectedSeed.keyId(), Timestamp.from(now), step);
    }

    Optional<PendingEnrollment> pending(UUID owner, UUID enrollment, UUID family, int version, Instant now) {
        return jdbc.query("""
                SELECT key_id, encrypted_seed FROM auth_mfa_enrollments
                WHERE user_id = ? AND id = ? AND family_id = ? AND session_token_version = ? AND expires_at > ?
                FOR UPDATE
                """, (row, index) -> new PendingEnrollment(new ProtectedSeed(row.getString("key_id"),
                row.getBytes("encrypted_seed"))), owner, enrollment, family, version, Timestamp.from(now))
                .stream().findFirst();
    }

    void start(UUID owner, UUID enrollment, UUID family, int version, Instant expiry, byte[] seed) {
        ProtectedSeed protectedSeed = seeds.encrypt(owner, Purpose.PENDING, seed);
        deletePending(owner);
        jdbc.update("""
                INSERT INTO auth_mfa_enrollments
                    (user_id, id, family_id, session_token_version, encrypted_seed, key_id, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, owner, enrollment, family, version, protectedSeed.ciphertext(), protectedSeed.keyId(),
                Timestamp.from(expiry));
    }

    void deletePending(UUID owner) {
        jdbc.update("DELETE FROM auth_mfa_enrollments WHERE user_id = ?", owner);
    }

    public record Settings(boolean enabled, int unusedRecoveryCodes) {}

    record PendingEnrollment(ProtectedSeed seed) {}

    private record Factor(ProtectedSeed seed, long lastAcceptedStep) {}
}
