package io.devflow.auth.schema;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.internal.mfa.MfaCleanupJob;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@ExtendWith(OutputCaptureExtension.class)
class MfaCleanupPostgresIntegrationTest extends SharedPostgresDatabase {

    private static final Database POSTGRES = newDevflowDatabase();
    private static final Instant NOW = Instant.parse("2026-12-19T03:45:00Z");
    private static final Instant BEFORE = NOW.minus(1, ChronoUnit.MICROS);
    private static final Instant AFTER = NOW.plus(1, ChronoUnit.MICROS);

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private JdbcTemplate jdbc;
    private MfaCleanupJob job;

    @BeforeEach
    void migrate() {
        String schema = "mfa_cleanup_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .load()
                .migrate();
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl() + "&currentSchema=" + schema,
                POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        var meters = new StaticListableBeanFactory();
        meters.addBean("testRegistry", registry);
        var metrics = new AuthMetrics(meters.getBeanProvider(MeterRegistry.class));
        job = new MfaCleanupJob(jdbc, new DataSourceTransactionManager(dataSource), metrics,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void purgesAtExpiryAndKeepsAttemptsStillInsideTheRollingWindow() {
        UUID expired = user();
        UUID atExpiry = user();
        UUID live = user();
        UUID orphanFamily = family(expired);
        UUID atExpiryFamily = family(atExpiry);
        UUID liveFamily = family(live);
        enrollment(expired, orphanFamily, BEFORE);
        enrollment(atExpiry, atExpiryFamily, NOW);
        enrollment(live, liveFamily, AFTER);
        challenge(expired, BEFORE);
        challenge(atExpiry, NOW);
        challenge(live, AFTER);
        attempt(expired, BEFORE.minus(Duration.ofMinutes(15)));
        attempt(atExpiry, NOW.minus(Duration.ofMinutes(15)));
        attempt(live, AFTER.minus(Duration.ofMinutes(15)));

        jdbc.update("DELETE FROM refresh_tokens WHERE family_id IN (?, ?)", orphanFamily, liveFamily);
        jdbc.update("UPDATE refresh_tokens SET used_at = ? WHERE family_id = ?", Timestamp.from(NOW), atExpiryFamily);

        job.purge();
        job.purge();

        assertThat(owners("auth_mfa_enrollments")).containsExactly(live);
        assertThat(owners("auth_mfa_challenges")).containsExactly(live);
        assertThat(owners("auth_mfa_verification_attempts")).containsExactly(live);
        assertThat(owners("auth_session_families")).containsExactlyInAnyOrder(atExpiry, live);
        assertThat(owners("refresh_tokens")).containsExactly(atExpiry);
        assertThat(purged("mfa_enrollment")).isEqualTo(2);
        assertThat(purged("mfa_challenge")).isEqualTo(2);
        assertThat(purged("mfa_verification_attempt")).isEqualTo(2);
        assertThat(purged("session_family")).isEqualTo(1);
        assertThat(registry.find("devflow.auth.cleanup_failures").counter()).isNull();
    }

    @Test
    void failedCommitRollsBackAndEmitsOnlyARedactedFailureSignal(CapturedOutput output) {
        UUID owner = user();
        UUID family = family(owner);
        enrollment(owner, family, BEFORE);
        challenge(owner, BEFORE);
        attempt(owner, BEFORE.minus(Duration.ofMinutes(15)));
        jdbc.execute("""
                CREATE FUNCTION fail_mfa_challenge_delete() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'auth-cleanup-test-private-detail';
                END;
                $$
                """);
        jdbc.execute("""
                CREATE CONSTRAINT TRIGGER fail_mfa_challenge_delete AFTER DELETE ON auth_mfa_challenges
                DEFERRABLE INITIALLY DEFERRED
                FOR EACH ROW EXECUTE FUNCTION fail_mfa_challenge_delete()
                """);

        job.purge();

        assertThat(owners("auth_mfa_enrollments")).containsExactly(owner);
        assertThat(owners("auth_mfa_challenges")).containsExactly(owner);
        assertThat(owners("auth_mfa_verification_attempts")).containsExactly(owner);
        assertThat(registry.find("devflow.auth.purged").meters()).isEmpty();
        assertThat(registry.get("devflow.auth.cleanup_failures").tag("kind", "mfa").counter().count()).isEqualTo(1);
        assertThat(output).contains("MFA cleanup failed")
                .doesNotContain("auth-cleanup-test-private-detail", owner.toString(), "MFA cleanup removed");

        jdbc.execute("DROP TRIGGER fail_mfa_challenge_delete ON auth_mfa_challenges");
        job.purge();
        assertThat(owners("auth_mfa_enrollments")).isEmpty();
        assertThat(owners("auth_mfa_challenges")).isEmpty();
        assertThat(owners("auth_mfa_verification_attempts")).isEmpty();
        assertThat(purged("mfa_enrollment")).isEqualTo(1);
    }

    private UUID user() {
        UUID user = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, password_hash, full_name) VALUES (?, ?, 'hash', 'Test user')
                """, user, user + "@example.test");
        return user;
    }

    private UUID family(UUID owner) {
        UUID family = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO refresh_tokens (id, family_id, user_id, expires_at, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, family, family, owner, Timestamp.from(NOW.plusSeconds(600)), Timestamp.from(NOW.minusSeconds(1)));
        return family;
    }

    private void enrollment(UUID owner, UUID family, Instant expiry) {
        jdbc.update("""
                INSERT INTO auth_mfa_enrollments
                    (user_id, family_id, session_token_version, encrypted_seed, key_id, expires_at)
                VALUES (?, ?, 0, decode('ab', 'hex'), 'key-1', ?)
                """, owner, family, Timestamp.from(expiry));
    }

    private void challenge(UUID owner, Instant expiry) {
        jdbc.update("""
                INSERT INTO auth_mfa_challenges
                    (user_id, session_token_version, challenge_hash, purpose, expires_at)
                VALUES (?, 0, ?, 'SIGN_IN', ?)
                """, owner, owner.toString().replace("-", "").repeat(2), Timestamp.from(expiry));
    }

    private void attempt(UUID owner, Instant time) {
        jdbc.update("INSERT INTO auth_mfa_verification_attempts (user_id, attempted_at) VALUES (?, ?)",
                owner, Timestamp.from(time));
    }

    private List<UUID> owners(String table) {
        return jdbc.queryForList("SELECT user_id FROM " + table, UUID.class);
    }

    private double purged(String kind) {
        return registry.get("devflow.auth.purged").tag("kind", kind).counter().count();
    }
}
