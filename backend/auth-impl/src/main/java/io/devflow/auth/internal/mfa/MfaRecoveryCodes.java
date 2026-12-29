package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MfaRecoveryCodes {

    private static final int CODE_COUNT = 10;
    private static final int CODE_BYTES = 16;
    private static final Pattern CODE_FORMAT = Pattern.compile("[A-Za-z0-9_-]{22}");

    private final JdbcTemplate jdbc;
    private final MfaEntropy entropy;
    private final MfaFactors factors;
    private final VerificationTokenGenerator hashes;

    MfaRecoveryCodes(JdbcTemplate jdbc, MfaEntropy entropy, VerificationTokenGenerator hashes, MfaFactors factors) {
        this.jdbc = jdbc;
        this.entropy = entropy;
        this.hashes = hashes;
        this.factors = factors;
    }

    /** Caller holds the account lock and commits the new factor state with this replacement. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<String> replace(UUID owner, Instant now) {
        List<String> batch = new ArrayList<>(CODE_COUNT);
        List<Object[]> rows = new ArrayList<>(CODE_COUNT);
        for (int i = 0; i < CODE_COUNT; i++) {
            String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy.bytes(CODE_BYTES));
            batch.add(raw);
            rows.add(new Object[] {UUID.randomUUID(), owner, hashes.hash(raw), Timestamp.from(now)});
        }
        jdbc.update("DELETE FROM auth_mfa_recovery_codes WHERE user_id = ?", owner);
        jdbc.batchUpdate("""
                INSERT INTO auth_mfa_recovery_codes (id, user_id, code_hash, issued_at) VALUES (?, ?, ?, ?)
                """, rows);
        return List.copyOf(batch);
    }

    /** Caller holds the account lock and only commits the spend with successful MFA sign-in. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean spend(UUID owner, String code, Instant now) {
        if (code == null || !CODE_FORMAT.matcher(code).matches()) {
            return false;
        }
        boolean claimed = jdbc.update("""
                UPDATE auth_mfa_recovery_codes SET used_at = GREATEST(issued_at, CAST(? AS TIMESTAMP WITH TIME ZONE))
                WHERE user_id = ? AND code_hash = ? AND used_at IS NULL
                """, Timestamp.from(now), owner, hashes.hash(code)) == 1;
        if (claimed) {
            factors.requireReadable(owner);
        }
        return claimed;
    }
}
