package io.devflow.auth.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Verifies the T-049 GitHub identity migration (identities, identity emails, OAuth flows) on PostgreSQL. */
@Testcontainers
class GitHubIdentityMigrationIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

    private String schema;
    private UUID user;
    private UUID otherUser;

    @BeforeEach
    void migrate() {
        schema = "auth_t049_" + UUID.randomUUID().toString().replace("-", "");
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .schemas(schema)
                .defaultSchema(schema)
                .load()
                .migrate();
        user = insertUser("x");
        otherUser = insertUser("x");
    }

    @Test
    void passwordHashIsNullable() {
        UUID passwordless = insertUser(null);

        assertThat(jdbc.queryForObject("SELECT password_hash FROM " + schema + ".users WHERE id = ?",
                String.class, passwordless)).isNull();
    }

    @Test
    void identityIsUniquePerProviderUserAndPerUserProvider() {
        insertIdentity(user, "GITHUB", "101");

        assertThatThrownBy(() -> insertIdentity(otherUser, "GITHUB", "101"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertIdentity(user, "GITHUB", "202"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void providerIsRestricted() {
        assertThatThrownBy(() -> insertIdentity(user, "GOOGLE", "101"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void identityAndItsEmailsAreDeletedWithTheirUser() {
        UUID identity = insertIdentity(user, "GITHUB", "303");
        jdbc.update("INSERT INTO " + schema + ".user_identity_emails(identity_id, email) VALUES (?, ?)",
                identity, "work@example.test");

        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + schema
                + ".user_identity_emails(identity_id, email) VALUES (?, ?)", identity, "work@example.test"))
                .isInstanceOf(DataIntegrityViolationException.class);

        jdbc.update("DELETE FROM " + schema + ".users WHERE id = ?", user);

        assertThat(count("user_identities")).isZero();
        assertThat(count("user_identity_emails")).isZero();
    }

    @Test
    void oauthFlowsHaveUniqueStateIntentCheckAndExpiryIndex() {
        insertFlow("a".repeat(64), "LOGIN", null);

        assertThatThrownBy(() -> insertFlow("a".repeat(64), "LOGIN", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFlow("b".repeat(64), "SOMETHING", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        // LINK and REAUTH need the user; LOGIN must not have one.
        assertThatThrownBy(() -> insertFlow("c".repeat(64), "LINK", null))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> insertFlow("d".repeat(64), "LOGIN", user))
                .isInstanceOf(DataIntegrityViolationException.class);
        insertFlow("e".repeat(64), "REAUTH", user);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pg_indexes WHERE schemaname = ? "
                + "AND tablename = 'oauth_flows' AND indexdef LIKE '%(expires_at)%'", Long.class, schema))
                .isEqualTo(1L);
    }

    @Test
    void oauthFlowsOfADeletedUserAreRemoved() {
        insertFlow("f".repeat(64), "LINK", user);

        jdbc.update("DELETE FROM " + schema + ".users WHERE id = ?", user);

        assertThat(count("oauth_flows")).isZero();
    }

    @Test
    void verificationTokensAcceptTheOAuthTypes() {
        insertToken("OAUTH_HANDOFF", "1".repeat(64));
        insertToken("OAUTH_REAUTH", "2".repeat(64));
        insertToken("PASSWORD_RESET", "3".repeat(64));

        assertThatThrownBy(() -> insertToken("SOMETHING_ELSE", "4".repeat(64)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID insertUser(String passwordHash) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + schema + ".users(id, email, password_hash, full_name) VALUES (?, ?, ?, 'T-049')",
                id, "t049-" + id + "@example.test", passwordHash);
        return id;
    }

    private UUID insertIdentity(UUID userId, String provider, String providerUserId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO " + schema + ".user_identities(id, user_id, provider, provider_user_id, linked_at) "
                + "VALUES (?, ?, ?, ?, now())", id, userId, provider, providerUserId);
        return id;
    }

    private void insertFlow(String stateHash, String intent, UUID userId) {
        jdbc.update("INSERT INTO " + schema + ".oauth_flows(state_hash, binding_hash, intent, user_id, code_verifier, "
                + "expires_at) VALUES (?, ?, ?, ?, 'verifier', now() + interval '10 minutes')",
                stateHash, "b".repeat(64), intent, userId);
    }

    private void insertToken(String type, String hash) {
        jdbc.update("INSERT INTO " + schema + ".verification_tokens(user_id, token_hash, type, expires_at) "
                + "VALUES (?, ?, ?, now() + interval '1 minute')", user, hash, type);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + schema + "." + table, Long.class);
    }
}
