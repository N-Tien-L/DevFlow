package io.devflow.split.fixture;

import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.contract.fixture.FixtureRunResult;
import io.devflow.split.contract.fixture.FixtureRunStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * JDBC-backed offline Auth bootstrap executor operating directly against the owned
 * {@code devflow_auth} PostgreSQL schema ({@code V50__auth_baseline.sql}).
 *
 * <p>Uses BCrypt password hashing, dedicated owner-local SQL writes (zero domain event
 * publishers, zero outbound mail), privacy-safe operator audit rows in
 * {@code workspace_security_audit_events}, per-step local commits for partial-commit
 * recovery, and strict conflict refusal without overwriting existing rows.
 */
public final class AuthBootstrapJdbcExecutor {

    static final String AUDIT_ACTION = "WORKSPACE_SETTINGS_UPDATED";
    static final String AUDIT_RESOURCE_TYPE = "FIXTURE_BOOTSTRAP";
    static final String AUDIT_ACTOR_KIND = "USER";

    private final DataSource dataSource;
    private final PasswordEncoder passwordEncoder;
    private final FixtureCredentialSource credentialSource;
    private final Clock clock;

    public AuthBootstrapJdbcExecutor(DataSource dataSource) {
        this(dataSource, new BCryptPasswordEncoder(), FixtureCredentialSource.randomGenerated(), Clock.systemUTC());
    }

    public AuthBootstrapJdbcExecutor(
            DataSource dataSource,
            PasswordEncoder passwordEncoder,
            FixtureCredentialSource credentialSource,
            Clock clock) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder must not be null");
        this.credentialSource = Objects.requireNonNull(credentialSource, "credentialSource must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    public FixtureRunResult execute(FixtureRunRequest request) {
        Optional<FixtureRunResult> guardRefusal = FixtureGuard.validate(request);
        if (guardRefusal.isPresent()) {
            return guardRefusal.get();
        }

        AuthBootstrapPlan plan = AuthBootstrapPlan.forRequest(request);
        String interruptStep = AuthBootstrapPlan.normalizeStep(request.interruptAfterStep());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);

            // Fail-closed conflict check BEFORE any write.
            Optional<FixtureRunResult> conflict = detectConflict(connection, plan);
            connection.rollback();
            if (conflict.isPresent()) {
                return conflict.get();
            }

            boolean allAlreadyCommitted = true;
            for (int i = 0; i < AuthBootstrapPlan.JDBC_STEP_ORDER.size(); i++) {
                String step = AuthBootstrapPlan.JDBC_STEP_ORDER.get(i);
                boolean inserted = applyStepIfMissing(connection, plan, step, now);
                if (inserted) {
                    allAlreadyCommitted = false;
                }
                connection.commit();

                boolean hasRemainingSteps = i < AuthBootstrapPlan.JDBC_STEP_ORDER.size() - 1;
                if (interruptStep != null && interruptStep.equals(step) && hasRemainingSteps) {
                    return new FixtureRunResult(
                            FixtureRunStatus.INTERRUPTED_PARTIAL_COMMIT,
                            "Interrupted after step '" + step + "' with local commit preserved",
                            null,
                            0,
                            0);
                }
            }

            return new FixtureRunResult(
                    FixtureRunStatus.COMPLETED,
                    allAlreadyCommitted
                            ? "Idempotent Auth bootstrap rerun verified"
                            : "Auth bootstrap completed",
                    plan.toManifest(),
                    0,
                    0);
        } catch (SQLException ex) {
            throw new IllegalStateException("Auth bootstrap database operation failed (SQLState " + ex.getSQLState() + ")", ex);
        }
    }

    private Optional<FixtureRunResult> detectConflict(Connection c, AuthBootstrapPlan plan) throws SQLException {
        if (userConflicts(c, plan.ownerEmail(), plan.ownerUserId())
                || userConflicts(c, plan.memberEmail(), plan.memberUserId())
                || userConflicts(c, plan.outsiderEmail(), plan.outsiderUserId())) {
            return Optional.of(FixtureGuard.refuse(
                    FixtureRunStatus.REFUSED_OWNER_CONFLICT,
                    "Existing fixture user conflicts with requested fixture version or identity"));
        }

        if (workspaceConflicts(c, plan.workspaceASlug(), plan.workspaceAId(), plan.ownerUserId(),
                plan.auditClaimFields(AuthBootstrapPlan.STEP_WORKSPACE_A))
                || workspaceConflicts(c, plan.workspaceBSlug(), plan.workspaceBId(), plan.outsiderUserId(),
                plan.auditClaimFields(AuthBootstrapPlan.STEP_WORKSPACE_B))) {
            return Optional.of(FixtureGuard.refuse(
                    FixtureRunStatus.REFUSED_OWNER_CONFLICT,
                    "Existing fixture workspace conflicts with requested fixture version or operator"));
        }

        if (memberConflicts(c, plan.workspaceAId(), plan.ownerUserId(), "OWNER")
                || memberConflicts(c, plan.workspaceAId(), plan.memberUserId(), "MEMBER")
                || memberConflicts(c, plan.workspaceBId(), plan.outsiderUserId(), "OWNER")) {
            return Optional.of(FixtureGuard.refuse(
                    FixtureRunStatus.REFUSED_OWNER_CONFLICT,
                    "Existing workspace membership conflicts with requested fixture role"));
        }

        if (identityConflicts(c, plan.ownerUserId(), plan.ownerGitHubId(), plan.ownerIdentityRowId())
                || identityConflicts(c, plan.memberUserId(), plan.memberGitHubId(), plan.memberIdentityRowId())) {
            return Optional.of(FixtureGuard.refuse(
                    FixtureRunStatus.REFUSED_OWNER_CONFLICT,
                    "Existing GitHub identity mapping conflicts with requested fixture binding"));
        }

        return Optional.empty();
    }

    private boolean applyStepIfMissing(Connection c, AuthBootstrapPlan plan, String step, Instant now)
            throws SQLException {
        boolean inserted = switch (step) {
            case AuthBootstrapPlan.STEP_USER_OWNER ->
                    insertUserIfMissing(c, plan.ownerUserId(), plan.ownerEmail(), "Fixture Owner", step, now);
            case AuthBootstrapPlan.STEP_USER_MEMBER ->
                    insertUserIfMissing(c, plan.memberUserId(), plan.memberEmail(), "Fixture Member", step, now);
            case AuthBootstrapPlan.STEP_USER_OUTSIDER ->
                    insertUserIfMissing(c, plan.outsiderUserId(), plan.outsiderEmail(), "Fixture Outsider", step, now);
            case AuthBootstrapPlan.STEP_WORKSPACE_A -> {
                boolean ws = insertWorkspaceIfMissing(c, plan.workspaceAId(), "Fixture Workspace A",
                        plan.workspaceASlug(), plan.ownerUserId(), now);
                boolean m1 = insertMemberIfMissing(c, plan.ownerMemberRowId(), plan.workspaceAId(),
                        plan.ownerUserId(), "OWNER", now);
                boolean m2 = insertMemberIfMissing(c, plan.memberMemberRowId(), plan.workspaceAId(),
                        plan.memberUserId(), "MEMBER", now);
                boolean audit = insertAuditIfMissing(c, plan.workspaceAAuditRowId(), plan.workspaceAId(),
                        plan.operatorAuditId(), plan.ownerUserId(), plan.auditClaimFields(step), now);
                yield ws || m1 || m2 || audit;
            }
            case AuthBootstrapPlan.STEP_WORKSPACE_B -> {
                boolean ws = insertWorkspaceIfMissing(c, plan.workspaceBId(), "Fixture Workspace B",
                        plan.workspaceBSlug(), plan.outsiderUserId(), now);
                boolean m1 = insertMemberIfMissing(c, plan.outsiderMemberRowId(), plan.workspaceBId(),
                        plan.outsiderUserId(), "OWNER", now);
                boolean audit = insertAuditIfMissing(c, plan.workspaceBAuditRowId(), plan.workspaceBId(),
                        plan.operatorAuditId(), plan.outsiderUserId(), plan.auditClaimFields(step), now);
                yield ws || m1 || audit;
            }
            case AuthBootstrapPlan.STEP_GITHUB_OWNER ->
                    insertIdentityIfMissing(c, plan.ownerIdentityRowId(), plan.ownerUserId(),
                            Long.toString(plan.ownerGitHubId()), plan.ownerGitHubLogin(), now);
            case AuthBootstrapPlan.STEP_GITHUB_MEMBER ->
                    insertIdentityIfMissing(c, plan.memberIdentityRowId(), plan.memberUserId(),
                            Long.toString(plan.memberGitHubId()), plan.memberGitHubLogin(), now);
            default -> throw new IllegalArgumentException("Unknown bootstrap step: " + step);
        };
        return inserted;
    }

    private boolean userConflicts(Connection c, String email, UUID expectedId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, email, status, email_verified_at FROM public.users WHERE email = ? OR id = ?")) {
            ps.setString(1, email);
            ps.setObject(2, expectedId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID actualId = rs.getObject("id", UUID.class);
                    String actualEmail = rs.getString("email");
                    String status = rs.getString("status");
                    if (!expectedId.equals(actualId)
                            || !email.equals(actualEmail)
                            || !"ACTIVE".equals(status)
                            || rs.getTimestamp("email_verified_at") == null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean workspaceConflicts(
            Connection c, String slug, UUID expectedId, UUID expectedOwnerId, String expectedClaimFields)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT id, slug, owner_id FROM public.workspaces WHERE slug = ? OR id = ?")) {
            ps.setString(1, slug);
            ps.setObject(2, expectedId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID actualId = rs.getObject("id", UUID.class);
                    String actualSlug = rs.getString("slug");
                    UUID actualOwner = rs.getObject("owner_id", UUID.class);
                    if (!expectedId.equals(actualId)
                            || !slug.equals(actualSlug)
                            || !expectedOwnerId.equals(actualOwner)) {
                        return true;
                    }
                    if (auditClaimConflicts(c, actualId, expectedClaimFields)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean auditClaimConflicts(Connection c, UUID workspaceId, String expectedClaimFields)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT changed_fields FROM public.workspace_security_audit_events
                WHERE workspace_id = ? AND resource_type = ?
                """)) {
            ps.setObject(1, workspaceId);
            ps.setString(2, AUDIT_RESOURCE_TYPE);
            try (ResultSet rs = ps.executeQuery()) {
                boolean found = false;
                while (rs.next()) {
                    found = true;
                    String actual = rs.getString("changed_fields");
                    if (!expectedClaimFields.equals(actual)) {
                        return true;
                    }
                }
                return !found;
            }
        }
    }

    private boolean memberConflicts(Connection c, UUID workspaceId, UUID userId, String expectedRole)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT role FROM public.workspace_members WHERE workspace_id = ? AND user_id = ?")) {
            ps.setObject(1, workspaceId);
            ps.setObject(2, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return !expectedRole.equals(rs.getString("role"));
                }
            }
        }
        return false;
    }

    private boolean identityConflicts(Connection c, UUID expectedUserId, long expectedGitHubId, UUID expectedRowId)
            throws SQLException {
        String providerUserId = Long.toString(expectedGitHubId);
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, user_id, provider_user_id FROM public.user_identities
                WHERE (provider = 'GITHUB' AND provider_user_id = ?)
                   OR (user_id = ? AND provider = 'GITHUB')
                   OR id = ?
                """)) {
            ps.setString(1, providerUserId);
            ps.setObject(2, expectedUserId);
            ps.setObject(3, expectedRowId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID actualId = rs.getObject("id", UUID.class);
                    UUID actualUser = rs.getObject("user_id", UUID.class);
                    String actualProviderId = rs.getString("provider_user_id");
                    if (!expectedRowId.equals(actualId)
                            || !expectedUserId.equals(actualUser)
                            || !providerUserId.equals(actualProviderId)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean insertUserIfMissing(
            Connection c, UUID userId, String email, String fullName, String logicalStep, Instant now)
            throws SQLException {
        if (existsById(c, "public.users", userId)) {
            return false;
        }
        String passwordHash = passwordEncoder.encode(credentialSource.passwordFor(logicalStep));
        Timestamp ts = Timestamp.from(now);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO public.users (
                    id, email, password_hash, full_name, status,
                    email_verified_at, token_version, password_changed_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'ACTIVE', ?, 0, ?, ?, ?)
                """)) {
            ps.setObject(1, userId);
            ps.setString(2, email);
            ps.setString(3, passwordHash);
            ps.setString(4, fullName);
            ps.setTimestamp(5, ts);
            ps.setTimestamp(6, ts);
            ps.setTimestamp(7, ts);
            ps.setTimestamp(8, ts);
            return ps.executeUpdate() == 1;
        }
    }

    private boolean insertWorkspaceIfMissing(
            Connection c, UUID workspaceId, String name, String slug, UUID ownerId, Instant now)
            throws SQLException {
        if (existsById(c, "public.workspaces", workspaceId)) {
            return false;
        }
        Timestamp ts = Timestamp.from(now);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO public.workspaces (
                    id, name, slug, owner_id, default_board_id, created_at, updated_at
                ) VALUES (?, ?, ?, ?, NULL, ?, ?)
                """)) {
            ps.setObject(1, workspaceId);
            ps.setString(2, name);
            ps.setString(3, slug);
            ps.setObject(4, ownerId);
            ps.setTimestamp(5, ts);
            ps.setTimestamp(6, ts);
            return ps.executeUpdate() == 1;
        }
    }

    private boolean insertMemberIfMissing(
            Connection c, UUID memberId, UUID workspaceId, UUID userId, String role, Instant now)
            throws SQLException {
        if (existsById(c, "public.workspace_members", memberId)) {
            return false;
        }
        Timestamp ts = Timestamp.from(now);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO public.workspace_members (
                    id, workspace_id, user_id, role, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            ps.setObject(1, memberId);
            ps.setObject(2, workspaceId);
            ps.setObject(3, userId);
            ps.setString(4, role);
            ps.setTimestamp(5, ts);
            ps.setTimestamp(6, ts);
            return ps.executeUpdate() == 1;
        }
    }

    private boolean insertAuditIfMissing(
            Connection c,
            UUID auditId,
            UUID workspaceId,
            UUID actorId,
            UUID subjectId,
            String changedFields,
            Instant now)
            throws SQLException {
        if (existsById(c, "public.workspace_security_audit_events", auditId)) {
            return false;
        }
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO public.workspace_security_audit_events (
                    id, workspace_id, action, resource_type, resource_id,
                    actor_kind, actor_id, subject_id, changed_fields, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            ps.setObject(1, auditId);
            ps.setObject(2, workspaceId);
            ps.setString(3, AUDIT_ACTION);
            ps.setString(4, AUDIT_RESOURCE_TYPE);
            ps.setObject(5, workspaceId);
            ps.setString(6, AUDIT_ACTOR_KIND);
            ps.setObject(7, actorId);
            ps.setObject(8, subjectId);
            ps.setString(9, changedFields);
            ps.setTimestamp(10, Timestamp.from(now));
            return ps.executeUpdate() == 1;
        }
    }

    private boolean insertIdentityIfMissing(
            Connection c,
            UUID identityId,
            UUID userId,
            String providerUserId,
            String providerLogin,
            Instant now)
            throws SQLException {
        if (existsById(c, "public.user_identities", identityId)) {
            return false;
        }
        Timestamp ts = Timestamp.from(now);
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO public.user_identities (
                    id, user_id, provider, provider_user_id, provider_login,
                    linked_at, last_sign_in_at, created_at, updated_at
                ) VALUES (?, ?, 'GITHUB', ?, ?, ?, NULL, ?, ?)
                """)) {
            ps.setObject(1, identityId);
            ps.setObject(2, userId);
            ps.setString(3, providerUserId);
            ps.setString(4, providerLogin);
            ps.setTimestamp(5, ts);
            ps.setTimestamp(6, ts);
            ps.setTimestamp(7, ts);
            return ps.executeUpdate() == 1;
        }
    }

    private static boolean existsById(Connection c, String tableName, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + tableName + " WHERE id = ?")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
