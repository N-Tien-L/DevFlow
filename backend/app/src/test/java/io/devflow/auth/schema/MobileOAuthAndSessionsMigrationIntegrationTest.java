package io.devflow.auth.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Verifies M-003 auth migration (mobile OAuth PKCE columns, OAUTH_MOBILE_HANDOFF, session families) on PostgreSQL 17. */
class MobileOAuthAndSessionsMigrationIntegrationTest extends SharedPostgresDatabase {

    private static final Database POSTGRES = newDevflowDatabase();

    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

    private String schema;
    private UUID user;

    @BeforeEach
    void setUp() {
        schema = "auth_m003_" + UUID.randomUUID().toString().replace("-", "");
    }

    private void migrateAll() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .load()
                .migrate();
        user = insertUser();
    }

    @Test
    void preservesExistingRefreshTokenFamilies() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .target("46")
                .load()
                .migrate();
        user = insertUser();
        UUID activeFamily = UUID.randomUUID();
        UUID revokedFamily = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-19T12:00:00Z");

        jdbc.update("INSERT INTO " + schema + ".refresh_tokens(id, family_id, user_id, expires_at, used_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                activeFamily, activeFamily, user, Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now),
                Timestamp.from(now.minusSeconds(120)));
        jdbc.update("INSERT INTO " + schema + ".refresh_tokens(id, family_id, user_id, expires_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), activeFamily, user, Timestamp.from(now.plusSeconds(7200)), Timestamp.from(now));
        jdbc.update("INSERT INTO " + schema + ".refresh_tokens(id, family_id, user_id, expires_at, revoked_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                revokedFamily, revokedFamily, user, Timestamp.from(now.plusSeconds(3600)), Timestamp.from(now),
                Timestamp.from(now.minusSeconds(60)));

        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .load()
                .migrate();

        assertThat(jdbc.queryForList("SELECT id FROM " + schema + ".auth_session_families WHERE user_id = ?",
                UUID.class, user)).containsExactlyInAnyOrder(activeFamily, revokedFamily);
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM " + schema
                + ".refresh_tokens WHERE family_id = ?", Boolean.class, revokedFamily)).isTrue();
    }

    @Test
    void oauthFlowsEnforceChannelAndMobileFieldConstraints() {
        migrateAll();

        // Valid WEB row keeps mobile cols null.
        jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, code_verifier, expires_at) "
                        + "VALUES (?, ?, 'LOGIN', 'v', now() + interval '10 minutes')",
                "a".repeat(64), "b".repeat(64));

        // WEB row cannot populate mobile cols.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, "
                        + "code_verifier, expires_at, client_type, pkce_code_challenge) "
                        + "VALUES (?, ?, 'LOGIN', 'v', now() + interval '10 minutes', 'WEB', ?)",
                "c".repeat(64), "b".repeat(64), "x".repeat(43)))
                .isInstanceOf(DataIntegrityViolationException.class);

        // Valid MOBILE LOGIN row with all three mobile fields.
        jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, code_verifier, expires_at, "
                        + "client_type, pkce_code_challenge, mobile_redirect_uri, client_state) "
                        + "VALUES (?, ?, 'LOGIN', 'v', now() + interval '10 minutes', 'MOBILE', ?, "
                        + "'devflow://oauth/github/callback', 'client-state-123456')",
                "d".repeat(64), "b".repeat(64), "y".repeat(43));

        // MOBILE LINK row names its user (V50); MFA enrollment stays browser-only.
        jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, user_id, code_verifier, "
                        + "expires_at, client_type, pkce_code_challenge, mobile_redirect_uri, client_state) "
                        + "VALUES (?, ?, 'LINK', ?, 'v', now() + interval '10 minutes', 'MOBILE', ?, "
                        + "'devflow://oauth/github/callback', 'client-state-123456')",
                "9".repeat(64), "b".repeat(64), user, "y".repeat(43));

        // MOBILE row must have all three mobile fields and a supported intent.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, "
                        + "code_verifier, expires_at, client_type, pkce_code_challenge, mobile_redirect_uri) "
                        + "VALUES (?, ?, 'LOGIN', 'v', now() + interval '10 minutes', 'MOBILE', ?, "
                        + "'devflow://oauth/github/callback')",
                "e".repeat(64), "b".repeat(64), "y".repeat(43)))
                .isInstanceOf(DataIntegrityViolationException.class);
        UUID family = UUID.randomUUID();
        jdbc.update("INSERT INTO " + schema + ".auth_session_families(id,user_id,family_started_at) VALUES (?,?,now())",
                family, user);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, "
                        + "user_id, code_verifier, expires_at, family_id, session_token_version, client_type, "
                        + "pkce_code_challenge, mobile_redirect_uri, client_state) "
                        + "VALUES (?, ?, 'MFA_ENROLLMENT', ?, 'v', now() + interval '10 minutes', ?, 0, 'MOBILE', ?, "
                        + "'devflow://oauth/github/callback', 'client-state-123456')",
                "f".repeat(64), "b".repeat(64), user, family, "y".repeat(43)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_oauth_flows_mobile_fields");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, "
                        + "code_verifier, expires_at, client_type) "
                        + "VALUES (?, ?, 'LOGIN', 'v', now() + interval '10 minutes', 'DESKTOP')",
                "1".repeat(64), "b".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void mobileCompletionsAcceptOnlyLinkAndReauthAndDisappearWithTheirUser() {
        migrateAll();
        String insert = "INSERT INTO " + schema + ".oauth_mobile_completions(user_id, intent, completion_hash, "
                + "provider_user_id, provider_login, verified_emails, expires_at) "
                + "VALUES (?, ?, ?, 42, 'octocat', '', now() + interval '1 minute')";

        jdbc.update(insert, user, "LINK", "5".repeat(64));
        jdbc.update(insert, user, "REAUTH", "6".repeat(64));
        assertThatThrownBy(() -> jdbc.update(insert, user, "LOGIN", "7".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(insert, user, "LINK", "5".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("DELETE FROM " + schema + ".users WHERE id = ?", user);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM " + schema + ".oauth_mobile_completions", Long.class))
                .isZero();
    }

    @Test
    void verificationTokensAcceptMobileHandoffAndMfaEnrollment() {
        migrateAll();

        jdbc.update("INSERT INTO " + schema + ".verification_tokens(user_id, token_hash, type, expires_at) "
                        + "VALUES (?, ?, 'OAUTH_MOBILE_HANDOFF', now() + interval '1 minute')",
                user, "2".repeat(64));
        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + schema
                        + ".verification_tokens(user_id, token_hash, type, expires_at) "
                        + "VALUES (?, ?, 'UNKNOWN_TYPE', now() + interval '1 minute')",
                user, "3".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class);

        UUID family = UUID.randomUUID();
        jdbc.update("INSERT INTO " + schema + ".auth_session_families(id,user_id,family_started_at) VALUES (?,?,now())", family, user);
        jdbc.update("INSERT INTO " + schema + ".verification_tokens(user_id,token_hash,type,expires_at,family_id,session_token_version) "
                + "VALUES (?, ?, 'OAUTH_MFA_ENROLLMENT', now() + interval '1 minute', ?, 0)", user, "4".repeat(64), family);
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + schema + ".users(id, email, password_hash, full_name) VALUES (?, ?, 'x', 'M-003')",
                id, "m003-" + id + "@example.test");
        return id;
    }
}
