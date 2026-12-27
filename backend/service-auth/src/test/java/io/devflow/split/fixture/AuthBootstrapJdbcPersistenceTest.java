package io.devflow.split.fixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureParticipantManifest;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.BaseCallback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.PostgreSQLContainer;

class AuthBootstrapJdbcPersistenceTest {

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withUsername("postgres")
            .withDatabaseName("devflow_auth");

    private static DriverManagerDataSource dataSource;
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder(4);

    @BeforeAll
    static void startDatabaseAndMigrate() throws SQLException {
        POSTGRES.start();
        dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA history");
            s.execute("CREATE EXTENSION pgcrypto");
        }
        Flyway.configure()
                .dataSource(dataSource)
                .defaultSchema("history")
                .locations("filesystem:src/main/resources/db/migration")
                .baselineOnMigrate(false)
                .createSchemas(false)
                .cleanDisabled(true)
                .failOnMissingLocations(true)
                .callbacks(new BaseCallback() {
                    @Override
                    public boolean supports(Event event, Context context) {
                        return event == Event.BEFORE_EACH_MIGRATE;
                    }

                    @Override
                    public void handle(Event event, Context context) {
                        try (Statement st = context.getConnection().createStatement()) {
                            st.execute("SET LOCAL search_path TO public");
                        } catch (SQLException e) {
                            throw new IllegalStateException("Cannot set search_path", e);
                        }
                    }
                })
                .load()
                .migrate();
    }

    @BeforeEach
    void resetTables() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute("""
                    TRUNCATE TABLE
                        public.workspace_security_audit_events,
                        public.user_identities,
                        public.workspace_members,
                        public.workspaces,
                        public.auth_mfa_factors,
                        public.auth_mfa_enrollments,
                        public.auth_mfa_challenges,
                        public.auth_mfa_recovery_codes,
                        public.refresh_tokens,
                        public.auth_session_families,
                        public.verification_tokens,
                        public.oauth_flows,
                        public.personal_access_tokens,
                        public.users
                    CASCADE
                    """);
        }
    }

    @Test
    void givenFreshV50Schema_whenRunningJdbcBootstrapTwice_thenIdempotentBcryptAndZeroForbiddenArtifacts()
            throws SQLException {
        Map<String, String> testPasswords = Map.of(
                AuthBootstrapPlan.STEP_USER_OWNER, "Test-Owner-Secret-123!",
                AuthBootstrapPlan.STEP_USER_MEMBER, "Test-Member-Secret-456!",
                AuthBootstrapPlan.STEP_USER_OUTSIDER, "Test-Outsider-Secret-789!");
        AuthBootstrapJdbcExecutor executor = new AuthBootstrapJdbcExecutor(
                dataSource, ENCODER, testPasswords::get, Clock.systemUTC());
        FixtureRunRequest request = new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "pg-happy-demo", Set.of("pg-happy-demo"),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-pg", null);

        FixtureRunResult first = executor.execute(request);
        FixtureRunResult second = executor.execute(request);

        assertEquals(FixtureRunStatus.COMPLETED, first.status());
        assertEquals(FixtureRunStatus.COMPLETED, second.status());
        assertEquals(first.manifest(), second.manifest());
        assertEquals(0, first.businessEventsEmitted());
        assertEquals(0, first.outboundEmailsSent());
        assertEquals(0, second.businessEventsEmitted());
        assertEquals(0, second.outboundEmailsSent());

        FixtureParticipantManifest m = first.manifest();
        assertNotNull(m);
        try (Connection c = dataSource.getConnection()) {
            assertEquals(3, count(c, "SELECT count(*) FROM public.users"));
            assertEquals(3, count(c, "SELECT count(*) FROM public.users WHERE status = 'ACTIVE' AND email_verified_at IS NOT NULL"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspaces"));
            assertEquals(3, count(c, "SELECT count(*) FROM public.workspace_members"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.user_identities WHERE provider = 'GITHUB'"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspace_security_audit_events WHERE resource_type = 'FIXTURE_BOOTSTRAP'"));

            // Verify BCrypt hashing (never plaintext).
            String ownerHash = passwordHashFor(c, m.ownerUserId());
            String memberHash = passwordHashFor(c, m.memberUserId());
            String outsiderHash = passwordHashFor(c, m.outsiderUserId());
            assertTrue(ownerHash.startsWith("$2"));
            assertTrue(ENCODER.matches(testPasswords.get(AuthBootstrapPlan.STEP_USER_OWNER), ownerHash));
            assertNotEquals(testPasswords.get(AuthBootstrapPlan.STEP_USER_OWNER), ownerHash);
            assertTrue(ENCODER.matches(testPasswords.get(AuthBootstrapPlan.STEP_USER_MEMBER), memberHash));
            assertTrue(ENCODER.matches(testPasswords.get(AuthBootstrapPlan.STEP_USER_OUTSIDER), outsiderHash));

            // Verify membership topology: Workspace A = owner(OWNER) + member(MEMBER), Workspace B = outsider(OWNER).
            assertEquals(1, countWithArgs(c,
                    "SELECT count(*) FROM public.workspace_members WHERE workspace_id = ? AND user_id = ? AND role = 'OWNER'",
                    m.workspaceAId(), m.ownerUserId()));
            assertEquals(1, countWithArgs(c,
                    "SELECT count(*) FROM public.workspace_members WHERE workspace_id = ? AND user_id = ? AND role = 'MEMBER'",
                    m.workspaceAId(), m.memberUserId()));
            assertEquals(1, countWithArgs(c,
                    "SELECT count(*) FROM public.workspace_members WHERE workspace_id = ? AND user_id = ? AND role = 'OWNER'",
                    m.workspaceBId(), m.outsiderUserId()));
            assertEquals(0, countWithArgs(c,
                    "SELECT count(*) FROM public.workspace_members WHERE workspace_id = ? AND user_id = ?",
                    m.workspaceAId(), m.outsiderUserId()));

            // Verify zero seeded MFA, refresh tokens, sessions, verification tokens, OAuth flows, or PATs.
            assertEquals(0, count(c, "SELECT count(*) FROM public.auth_mfa_factors"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.auth_mfa_enrollments"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.auth_mfa_challenges"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.auth_mfa_recovery_codes"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.refresh_tokens"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.auth_session_families"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.verification_tokens"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.oauth_flows"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.personal_access_tokens"));
        }
    }

    @Test
    void givenInterruptedJdbcBootstrap_whenResuming_thenCommitsRemainingStepsAndPreservesIds()
            throws SQLException {
        AuthBootstrapJdbcExecutor executor = new AuthBootstrapJdbcExecutor(
                dataSource, ENCODER, FixtureCredentialSource.randomGenerated(), Clock.systemUTC());
        String target = "pg-interrupt-demo";

        FixtureRunResult interrupted = executor.execute(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-pg", "workspace-a"));
        assertEquals(FixtureRunStatus.INTERRUPTED_PARTIAL_COMMIT, interrupted.status());
        assertNull(interrupted.manifest());

        try (Connection c = dataSource.getConnection()) {
            assertEquals(3, count(c, "SELECT count(*) FROM public.users"));
            assertEquals(1, count(c, "SELECT count(*) FROM public.workspaces"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspace_members"));
            assertEquals(1, count(c, "SELECT count(*) FROM public.workspace_security_audit_events"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.user_identities"));
        }

        FixtureRunResult resumed = executor.execute(new FixtureRunRequest(
                FixtureEnvironment.STAGING_ISOLATED, target, Set.of(target),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-pg", null));
        assertEquals(FixtureRunStatus.COMPLETED, resumed.status());
        assertNotNull(resumed.manifest());

        try (Connection c = dataSource.getConnection()) {
            assertEquals(3, count(c, "SELECT count(*) FROM public.users"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspaces"));
            assertEquals(3, count(c, "SELECT count(*) FROM public.workspace_members"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspace_security_audit_events"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.user_identities"));
        }
    }

    @Test
    void givenClaimedJdbcTarget_whenOperatorOrVersionConflicts_thenRefusesWithoutOverwriting()
            throws SQLException {
        AuthBootstrapJdbcExecutor executor = new AuthBootstrapJdbcExecutor(
                dataSource, ENCODER, FixtureCredentialSource.randomGenerated(), Clock.systemUTC());
        String target = "pg-conflict-demo";

        FixtureRunRequest baseline = new FixtureRunRequest(
                FixtureEnvironment.RESTRICTED_DEMO, target, Set.of(target),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-owner", null);
        FixtureRunResult initial = executor.execute(baseline);
        assertEquals(FixtureRunStatus.COMPLETED, initial.status());

        FixtureRunResult operatorDrift = executor.execute(new FixtureRunRequest(
                FixtureEnvironment.RESTRICTED_DEMO, target, Set.of(target),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-intruder", null));
        FixtureRunResult versionDrift = executor.execute(new FixtureRunRequest(
                FixtureEnvironment.RESTRICTED_DEMO, target, Set.of(target),
                "d3-v2", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-owner", null));

        assertEquals(FixtureRunStatus.REFUSED_OWNER_CONFLICT, operatorDrift.status());
        assertNull(operatorDrift.manifest());
        assertEquals(FixtureRunStatus.REFUSED_OWNER_CONFLICT, versionDrift.status());
        assertNull(versionDrift.manifest());

        try (Connection c = dataSource.getConnection()) {
            assertEquals(3, count(c, "SELECT count(*) FROM public.users"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspaces"));
            assertEquals(2, count(c, "SELECT count(*) FROM public.workspace_security_audit_events"));
        }

        FixtureRunResult verifyUnchanged = executor.execute(baseline);
        assertEquals(FixtureRunStatus.COMPLETED, verifyUnchanged.status());
        assertEquals(initial.manifest(), verifyUnchanged.manifest());
    }

    @Test
    void givenRefusedRequests_whenCallingJdbcExecutor_thenWritesZeroRows() throws SQLException {
        AuthBootstrapJdbcExecutor executor = new AuthBootstrapJdbcExecutor(
                dataSource, ENCODER, FixtureCredentialSource.randomGenerated(), Clock.systemUTC());

        assertEquals(FixtureRunStatus.REFUSED_PRODUCTION_TARGET, executor.execute(new FixtureRunRequest(
                FixtureEnvironment.PRODUCTION, "prod-pg", Set.of("prod-pg"),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-pg", null)).status());
        assertEquals(FixtureRunStatus.REFUSED_UNLISTED_TARGET, executor.execute(new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "other-pg", Set.of("allowed-pg"),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "op-pg", null)).status());
        assertEquals(FixtureRunStatus.REFUSED_INVALID_INVOCATION, executor.execute(new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "allowed-pg", Set.of("allowed-pg"),
                "d3-v1", FixtureInvocationMode.BROKER_MESSAGE, false, "op-pg", null)).status());
        assertEquals(FixtureRunStatus.REFUSED_CLIENT_SUPPRESSION_FLAG, executor.execute(new FixtureRunRequest(
                FixtureEnvironment.LOCAL_ISOLATED, "allowed-pg", Set.of("allowed-pg"),
                "d3-v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, true, "op-pg", null)).status());

        try (Connection c = dataSource.getConnection()) {
            assertEquals(0, count(c, "SELECT count(*) FROM public.users"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.workspaces"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.workspace_members"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.user_identities"));
            assertEquals(0, count(c, "SELECT count(*) FROM public.workspace_security_audit_events"));
        }
    }

    private static String passwordHashFor(Connection c, UUID userId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT password_hash FROM public.users WHERE id = ?")) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static int count(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private static int countWithArgs(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }
}
