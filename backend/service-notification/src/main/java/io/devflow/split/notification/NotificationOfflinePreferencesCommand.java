package io.devflow.split.notification;

import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * T-085 D4 Task 6.4: Offline owner-local fixture command for Notification baseline preferences (design.md §6).
 *
 * <p>Enables ONLY the in-app CI_FAILURE channel (email OFF, push OFF, other categories OFF),
 * creates zero synthetic device tokens, zero preloaded inbox items, and zero receipts.
 */
public final class NotificationOfflinePreferencesCommand {

    private static final List<String> ALL_CATEGORIES = List.of(
            "ASSIGNMENT", "COMMENT", "MENTION", "CI_FAILURE", "DEADLINE_RISK");

    private final DataSource notificationDataSource;

    public NotificationOfflinePreferencesCommand(DataSource notificationDataSource) {
        this.notificationDataSource = notificationDataSource;
    }

    public void execute(FixtureRunRequest request, List<UUID> demoUserIds) throws SQLException {
        validateRequest(request);
        String env = request.environment().name();
        String ver = request.fixtureVersion();
        String op = request.operatorId();

        try (Connection conn = notificationDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                for (UUID userId : demoUserIds) {
                    String logicalKey = "notif-prefs:" + userId;
                    if (existsIdempotency(conn, env, ver, logicalKey)) {
                        continue;
                    }
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO notification_preferences (user_id, push_enabled, quiet_hours_enabled)
                            VALUES (?, false, false)
                            ON CONFLICT (user_id) DO UPDATE SET push_enabled = false
                            """)) {
                        ps.setObject(1, userId);
                        ps.executeUpdate();
                    }
                    for (String category : ALL_CATEGORIES) {
                        boolean inApp = "CI_FAILURE".equals(category);
                        try (PreparedStatement ps = conn.prepareStatement("""
                                INSERT INTO notification_channels (user_id, category, in_app, email_mode)
                                VALUES (?, ?, ?, 'OFF')
                                ON CONFLICT (user_id, category) DO UPDATE
                                SET in_app = EXCLUDED.in_app, email_mode = 'OFF'
                                """)) {
                            ps.setObject(1, userId);
                            ps.setString(2, category);
                            ps.setBoolean(3, inApp);
                            ps.executeUpdate();
                        }
                    }
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO split_fixture_idempotency (
                                environment, fixture_version, logical_key, resource_id, resource_key, operator_id
                            ) VALUES (?, ?, ?, ?, 'CI_FAILURE_IN_APP_ONLY', ?)
                            """)) {
                        ps.setString(1, env);
                        ps.setString(2, ver);
                        ps.setString(3, logicalKey);
                        ps.setObject(4, userId);
                        ps.setString(5, op);
                        ps.executeUpdate();
                    }
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private static boolean existsIdempotency(Connection conn, String env, String ver, String key) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT 1 FROM split_fixture_idempotency
                WHERE environment = ? AND fixture_version = ? AND logical_key = ?
                """)) {
            ps.setString(1, env);
            ps.setString(2, ver);
            ps.setString(3, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void validateRequest(FixtureRunRequest req) {
        if (req == null || !req.environment().isAllowedForFixtures()) {
            throw new IllegalStateException("Fixture refused: environment not allowed");
        }
        if (req.invocationMode() != FixtureInvocationMode.OFFLINE_OPERATOR_CLI) {
            throw new IllegalStateException("Fixture refused: only OFFLINE_OPERATOR_CLI is permitted");
        }
        if (req.clientSuppressionFlagPresent()) {
            throw new IllegalStateException("Fixture refused: client suppression flag is forbidden");
        }
        if (req.targetIdentifier().isBlank() || !req.allowlistedTargets().contains(req.targetIdentifier())) {
            throw new IllegalStateException("Fixture refused: target not in allowlist");
        }
        if (req.operatorId().isBlank() || req.fixtureVersion().isBlank()) {
            throw new IllegalArgumentException("Fixture refused: operatorId and fixtureVersion are required");
        }
    }
}
