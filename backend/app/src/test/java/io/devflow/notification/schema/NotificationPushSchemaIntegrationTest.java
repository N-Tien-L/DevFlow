package io.devflow.notification.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.testsupport.SharedPostgresDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

class NotificationPushSchemaIntegrationTest extends SharedPostgresDatabase {

    static final Database POSTGRES = newPostgresDatabase();

    @Test
    void upgradesExistingDataAndEnforcesDeviceTokensPreferencesAndWorkspaceMuteScope() throws Exception {
        String url = POSTGRES.getJdbcUrl();
        String user = POSTGRES.getUsername();
        String password = POSTGRES.getPassword();

        Flyway.configure().dataSource(url, user, password).target("47").load().migrate();

        UUID existingUser = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            insertUser(connection, existingUser);
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO notification_preferences (user_id) VALUES (?)")) {
                ps.setObject(1, existingUser);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id)
                    VALUES (?, ?, 'BOARD', ?)
                    """)) {
                ps.setObject(1, existingUser);
                ps.setObject(2, workspaceId);
                ps.setObject(3, boardId);
                ps.executeUpdate();
            }
        }

        Flyway flyway = Flyway.configure().dataSource(url, user, password).load();
        flyway.migrate();
        flyway.validate();

        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            // 1. Existing notification_preferences row gets concrete defaults.
            try (PreparedStatement ps = connection.prepareStatement("""
                    SELECT push_enabled, quiet_hours_enabled, quiet_hours_start::text,
                           quiet_hours_end::text, critical_bypass_enabled, snooze_until
                    FROM notification_preferences WHERE user_id = ?
                    """)) {
                ps.setObject(1, existingUser);
                try (var rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getBoolean("push_enabled")).isTrue();
                    assertThat(rs.getBoolean("quiet_hours_enabled")).isFalse();
                    assertThat(rs.getString(3)).startsWith("22:00");
                    assertThat(rs.getString(4)).startsWith("07:00");
                    assertThat(rs.getBoolean("critical_bypass_enabled")).isTrue();
                    assertThat(rs.getObject("snooze_until")).isNull();
                }
            }

            // 2. notification_mutes accepts WORKSPACE, preserves existing BOARD row, rejects invalid scope.
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id)
                    VALUES (?, ?, 'WORKSPACE', ?)
                    """)) {
                ps.setObject(1, existingUser);
                ps.setObject(2, workspaceId);
                ps.setObject(3, workspaceId);
                assertThat(ps.executeUpdate()).isOne();
            }
            assertThatThrownBy(() -> {
                try (PreparedStatement ps = connection.prepareStatement("""
                        INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id)
                        VALUES (?, ?, 'COMMENT', ?)
                        """)) {
                    ps.setObject(1, existingUser);
                    ps.setObject(2, workspaceId);
                    ps.setObject(3, UUID.randomUUID());
                    ps.executeUpdate();
                }
            }).isInstanceOf(SQLException.class);

            // 3. notification_device_tokens enforces unique(user_id, token), platform check, and user cascade.
            UUID otherUser = UUID.randomUUID();
            insertUser(connection, otherUser);
            String token = "ExponentPushToken[schemaTestToken1234]";

            insertDevice(connection, existingUser, token, "IOS");
            assertThatThrownBy(() -> insertDevice(connection, existingUser, token, "ANDROID"))
                    .isInstanceOf(SQLException.class);
            // Same token is allowed on a different user row (application layer revokes prior active row).
            insertDevice(connection, otherUser, token, "ANDROID");
            assertThatThrownBy(() -> insertDevice(connection, otherUser, "ExponentPushToken[badPlatform12345]", "WEB"))
                    .isInstanceOf(SQLException.class);

            // 4. Verify required indexes exist.
            try (Statement stmt = connection.createStatement();
                 var rs = stmt.executeQuery("""
                         SELECT indexname, indexdef FROM pg_indexes
                         WHERE tablename IN ('notification_device_tokens', 'notification_mutes')
                         """)) {
                Map<String, String> indexes = new HashMap<>();
                while (rs.next()) {
                    indexes.put(rs.getString("indexname"), rs.getString("indexdef"));
                }
                assertThat(indexes).containsKeys(
                        "idx_notification_device_tokens_user_active",
                        "idx_notification_device_tokens_token_active",
                        "idx_notification_device_tokens_revoked_at",
                        "idx_notification_mutes_user_created");
                assertThat(indexes.get("idx_notification_device_tokens_user_active"))
                        .contains("revoked_at IS NULL");
                assertThat(indexes.get("idx_notification_device_tokens_token_active"))
                        .contains("revoked_at IS NULL");
                assertThat(indexes.get("idx_notification_device_tokens_revoked_at"))
                        .contains("revoked_at IS NOT NULL");
            }

            // 5. Deleting a user cascades device tokens.
            try (PreparedStatement ps = connection.prepareStatement("DELETE FROM users WHERE id = ?")) {
                ps.setObject(1, otherUser);
                assertThat(ps.executeUpdate()).isOne();
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT count(*) FROM notification_device_tokens WHERE user_id = ?")) {
                ps.setObject(1, otherUser);
                try (var rs = ps.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isZero();
                }
            }
        }
    }

    private static void insertUser(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO users (id, email, full_name, password_hash, status, email_verified_at)
                VALUES (?, ?, 'Schema Test', 'fixture', 'ACTIVE', ?)
                """)) {
            ps.setObject(1, id);
            ps.setString(2, id + "@example.test");
            ps.setObject(3, OffsetDateTime.of(2026, 12, 20, 0, 0, 0, 0, ZoneOffset.UTC));
            ps.executeUpdate();
        }
    }

    private static void insertDevice(Connection connection, UUID userId, String token, String platform)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO notification_device_tokens (user_id, token, platform)
                VALUES (?, ?, ?)
                """)) {
            ps.setObject(1, userId);
            ps.setString(2, token);
            ps.setString(3, platform);
            ps.executeUpdate();
        }
    }
}
