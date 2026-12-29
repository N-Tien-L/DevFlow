package io.devflow.auth.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class MfaSessionMigrationIntegrationTest extends SharedPostgresDatabase {

    private static final Database POSTGRES = newDevflowDatabase();
    private static final Instant FIRST = Instant.parse("2020-01-01T01:00:00Z");
    private static final Instant SECOND = FIRST.plusSeconds(60);
    private static final Instant THIRD = SECOND.plusSeconds(60);
    private static final Instant FUTURE = Instant.parse("2099-01-01T00:00:00Z");

    private final String schema = "auth_t072_" + UUID.randomUUID().toString().replace("-", "");
    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl() + "&currentSchema=" + schema, POSTGRES.getUsername(), POSTGRES.getPassword()));

    @Test
    void upgradePreservesProvenFamiliesAndRevokesOnlyEligibleAmbiguousRows() {
        migrate("45");
        UUID owner = user(0);
        UUID advanced = user(3);
        UUID family = UUID.randomUUID();
        refresh(family, family, owner, FIRST, FUTURE, null);
        UUID middle = refresh(UUID.randomUUID(), family, owner, SECOND, FUTURE, null);
        UUID latest = refresh(UUID.randomUUID(), family, owner, THIRD, FUTURE, null);
        jdbc.update("UPDATE refresh_tokens SET used_at = ? WHERE id IN (?, ?)", time(THIRD), family, middle);

        UUID purgedRoot = UUID.randomUUID();
        UUID surviving = refresh(UUID.randomUUID(), purgedRoot, owner, SECOND, FUTURE, null);
        UUID advancedFamily = UUID.randomUUID();
        UUID ambiguous = refresh(advancedFamily, advancedFamily, advanced, FIRST, FUTURE, null);
        UUID preRevoked = refresh(UUID.randomUUID(), advancedFamily, advanced, SECOND, FUTURE, THIRD);
        UUID expired = refresh(UUID.randomUUID(), advancedFamily, advanced, FIRST, SECOND, null);

        migrate("latest");

        for (UUID id : List.of(family, middle, latest)) {
            assertThat(metadata(id)).isEqualTo(new Metadata(family, 0, FIRST, FUTURE, null, null));
        }
        assertThat(jdbc.queryForObject("SELECT used_at FROM refresh_tokens WHERE id = ?", Timestamp.class, middle))
                .isEqualTo(time(THIRD));
        assertThat(metadata(surviving)).isEqualTo(new Metadata(purgedRoot, 0, SECOND, FUTURE, null, null));
        assertThat(metadata(ambiguous).version()).isNull();
        assertThat(metadata(ambiguous).revokedAt()).isAfterOrEqualTo(THIRD);
        assertThat(metadata(preRevoked)).isEqualTo(new Metadata(advancedFamily, null, FIRST, FUTURE, THIRD, null));
        assertThat(metadata(expired)).isEqualTo(new Metadata(advancedFamily, null, FIRST, SECOND, null, null));
    }

    @Test
    void freshSchemaAcceptsLegacyWritesAndProtectsFamilyOwnership() {
        migrate("latest");
        UUID owner = user(0);
        UUID other = user(2);
        UUID family = UUID.randomUUID();
        refresh(family, family, owner, FIRST, FUTURE, null);
        UUID successor = refresh(UUID.randomUUID(), family, owner, THIRD, FUTURE, null);
        jdbc.update("DELETE FROM refresh_tokens WHERE id = ?", family);
        UUID last = refresh(UUID.randomUUID(), family, owner, THIRD, FUTURE, null);
        assertThat(metadata(successor)).isEqualTo(new Metadata(family, 0, FIRST, FUTURE, null, null));
        assertThat(metadata(last)).isEqualTo(metadata(successor));
        assertThatThrownBy(() -> refresh(UUID.randomUUID(), family, other, THIRD, FUTURE, null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> enroll(other, family)).isInstanceOf(DataIntegrityViolationException.class);

        UUID unknown = UUID.randomUUID();
        refresh(unknown, unknown, other, FIRST, FUTURE, null);
        assertThat(metadata(unknown)).isEqualTo(new Metadata(unknown, null, FIRST, FUTURE, null, null));

        UUID explicit = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO refresh_tokens
                    (id, family_id, user_id, created_at, expires_at, session_token_version, family_started_at, device_label)
                VALUES (?, ?, ?, ?, ?, 2, ?, 'Browser on Linux')
                """, explicit, explicit, other, time(THIRD), time(FUTURE), time(THIRD));
        assertThat(metadata(explicit))
                .isEqualTo(new Metadata(explicit, 2, THIRD, FUTURE, null, "Browser on Linux"));
    }

    @Test
    void mfaStateHasBoundedPurposeAndCascadesWithTheOwner() {
        migrate("latest");
        UUID owner = user(0);
        UUID other = user(0);
        UUID family = UUID.randomUUID();
        UUID otherFamily = UUID.randomUUID();
        refresh(family, family, owner, FIRST, FUTURE, null);
        refresh(otherFamily, otherFamily, other, FIRST, FUTURE, null);
        jdbc.update("""
                INSERT INTO auth_mfa_factors (user_id, encrypted_seed, key_id, activated_at, last_accepted_step)
                VALUES (?, decode('ab', 'hex'), 'key-1', ?, 42)
                """, owner, time(FIRST));
        enroll(owner, family);
        assertThatThrownBy(() -> enroll(owner, family)).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> enrollmentFlow(owner, otherFamily, "1"))
                .isInstanceOf(DataIntegrityViolationException.class);
        enrollmentFlow(owner, family, "2");
        verificationGrant(owner, family, "1", "OAUTH_MFA_ENROLLMENT", 0);
        assertThatThrownBy(() -> verificationGrant(owner, null, "2", "OAUTH_MFA_ENROLLMENT", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> verificationGrant(owner, otherFamily, "3", "OAUTH_MFA_ENROLLMENT", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> verificationGrant(owner, family, "4", "OAUTH_REAUTH", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        verificationGrant(owner, null, "5", "OAUTH_REAUTH", null);

        challenge(owner, "1", "SIGN_IN", 5);
        assertThatThrownBy(() -> challenge(other, "1", "SIGN_IN", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> challenge(owner, "2", "ENROLLMENT", 0))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> challenge(owner, "3", "SIGN_IN", 6))
                .isInstanceOf(DataIntegrityViolationException.class);
        recoveryCode(owner);
        recoveryCode(other);
        assertThatThrownBy(() -> recoveryCode(owner)).isInstanceOf(DataIntegrityViolationException.class);
        jdbc.update("INSERT INTO auth_mfa_verification_attempts (user_id, attempted_at) VALUES (?, ?)",
                owner, time(FIRST));

        jdbc.update("DELETE FROM users WHERE id = ?", owner);

        for (String table : List.of("refresh_tokens", "auth_session_families", "auth_mfa_factors",
                "auth_mfa_enrollments", "auth_mfa_challenges", "auth_mfa_recovery_codes",
                "auth_mfa_verification_attempts", "oauth_flows", "verification_tokens")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE user_id = ?",
                    Integer.class, owner)).as(table).isZero();
        }
        assertThat(metadata(otherFamily).version()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mfa_recovery_codes WHERE user_id = ?",
                Integer.class, other)).isEqualTo(1);
    }

    private void migrate(String target) {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .target(target)
                .load()
                .migrate();
    }

    private UUID user(int version) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, password_hash, full_name, token_version)
                VALUES (?, ?, 'hash', 'Test user', ?)
                """, id, id + "@example.test", version);
        return id;
    }

    private UUID refresh(UUID id, UUID family, UUID owner, Instant created, Instant expires, Instant revoked) {
        jdbc.update("""
                INSERT INTO refresh_tokens (id, family_id, user_id, created_at, expires_at, revoked_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, family, owner, time(created), time(expires), revoked == null ? null : time(revoked));
        return id;
    }

    private Metadata metadata(UUID id) {
        return jdbc.queryForObject("""
                SELECT family_id, session_token_version, family_started_at, expires_at, revoked_at, device_label
                FROM refresh_tokens WHERE id = ?
                """, (rs, rowNum) -> new Metadata(rs.getObject("family_id", UUID.class),
                rs.getObject("session_token_version", Integer.class), rs.getTimestamp("family_started_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getTimestamp("revoked_at") == null ? null : rs.getTimestamp("revoked_at").toInstant(),
                rs.getString("device_label")), id);
    }

    private void enroll(UUID owner, UUID family) {
        jdbc.update("""
                INSERT INTO auth_mfa_enrollments
                    (user_id, family_id, session_token_version, encrypted_seed, key_id, expires_at)
                VALUES (?, ?, 0, decode('ab', 'hex'), 'key-1', ?)
                """, owner, family, time(FUTURE));
    }

    private void enrollmentFlow(UUID owner, UUID family, String digest) {
        jdbc.update("""
                INSERT INTO oauth_flows (user_id, family_id, session_token_version, intent, state_hash,
                                         binding_hash, code_verifier, expires_at)
                VALUES (?, ?, 0, 'MFA_ENROLLMENT', ?, ?, 'verifier', ?)
                """, owner, family, digest.repeat(64), "b".repeat(64), time(FUTURE));
    }

    private void verificationGrant(UUID owner, UUID family, String digest, String purpose, Integer version) {
        jdbc.update("""
                INSERT INTO verification_tokens
                    (user_id, family_id, session_token_version, token_hash, type, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, owner, family, version, digest.repeat(64), purpose, time(FUTURE));
    }

    private void challenge(UUID owner, String digest, String purpose, int attempts) {
        jdbc.update("""
                INSERT INTO auth_mfa_challenges
                    (user_id, session_token_version, challenge_hash, purpose, attempt_count, expires_at)
                VALUES (?, 0, ?, ?, ?, ?)
                """, owner, digest.repeat(64), purpose, attempts, time(FUTURE));
    }

    private void recoveryCode(UUID owner) {
        jdbc.update("""
                INSERT INTO auth_mfa_recovery_codes (user_id, code_hash, issued_at) VALUES (?, ?, ?)
                """, owner, "c".repeat(64), time(FIRST));
    }

    private static Timestamp time(Instant instant) {
        return Timestamp.from(instant);
    }

    private record Metadata(UUID family, Integer version, Instant startedAt, Instant expiresAt,
                            Instant revokedAt, String deviceLabel) {}
}
