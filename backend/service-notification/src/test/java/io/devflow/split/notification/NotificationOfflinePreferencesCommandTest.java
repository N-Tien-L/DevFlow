package io.devflow.split.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * T-085 D4 Task 6.4: Offline Notification preferences fixture verification on PostgreSQL 17 (V54+V56).
 * Runs twice on fresh stacks with Notification consumer UP and DOWN and verifies only in-app CI_FAILURE
 * is enabled, push is OFF, and zero device tokens, receipts, or notifications exist.
 */
class NotificationOfflinePreferencesCommandTest {

    @Test
    void givenFreshNotificationDatabases_whenRunningTwiceWithConsumerUpAndDown_thenOnlyCiFailureInAppAndZeroSideEffects()
            throws Exception {
        for (boolean consumerRunning : List.of(true, false)) {
            try (var pg = new PostgreSQLContainer<>("postgres:17-alpine")
                    .withUsername("postgres").withDatabaseName("devflow_notification")) {
                pg.start();
                var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                try (Connection c = ds.getConnection(); var st = c.createStatement()) {
                    st.execute("CREATE SCHEMA history");
                    st.execute("CREATE EXTENSION pgcrypto");
                }
                Flyway.configure().dataSource(ds).locations("classpath:db/migration").schemas("history").defaultSchema("public").load().migrate();

                var consumer = new NotificationSplitConsumer(
                        ds,
                        new JdbcSplitTransportStore(ds, "ops-token"),
                        new NotificationScopedReadGateway() {
                            @Override
                            public java.util.Optional<UUID> activeBoardId(UUID workspaceId, UUID taskId) {
                                return java.util.Optional.of(new UUID(0, 1));
                            }

                            @Override
                            public boolean isWorkspaceMember(UUID w, UUID u) {
                                return true;
                            }

                            @Override
                            public List<UUID> currentOrderedAssigneeIds(UUID w, UUID t) {
                                return List.of();
                            }
                        });
                if (!consumerRunning) {
                    consumer.stop();
                }

                var cmd = new NotificationOfflinePreferencesCommand(ds);
                UUID ownerId = UUID.randomUUID();
                UUID memberId = UUID.randomUUID();
                var req = new FixtureRunRequest(
                        FixtureEnvironment.STAGING_ISOLATED, "staging.local", Set.of("staging.local"),
                        "v1", FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, "ops-tien", null);

                // Run twice
                cmd.execute(req, List.of(ownerId, memberId));
                cmd.execute(req, List.of(ownerId, memberId));

                // Restart consumer after offline seed
                consumer.start();

                assertEquals(2L, count(ds, "notification_preferences"));
                assertEquals(0L, count(ds, "notification_device_tokens"));
                assertEquals(0L, count(ds, "notifications"));
                assertEquals(0L, count(ds, "notification_receipts"));
                assertEquals(0L, count(ds, "split_transport_receipts"));

                try (Connection c = ds.getConnection();
                        PreparedStatement ps = c.prepareStatement(
                                "SELECT push_enabled FROM notification_preferences WHERE user_id = ?")) {
                    ps.setObject(1, ownerId);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertTrue(rs.next());
                        assertFalse(rs.getBoolean(1), "Push must remain OFF by default");
                    }
                }
                try (Connection c = ds.getConnection();
                        PreparedStatement ps = c.prepareStatement(
                                "SELECT category, in_app, email_mode FROM notification_channels WHERE user_id = ?")) {
                    ps.setObject(1, ownerId);
                    try (ResultSet rs = ps.executeQuery()) {
                        int rows = 0;
                        while (rs.next()) {
                            rows++;
                            String cat = rs.getString(1);
                            boolean inApp = rs.getBoolean(2);
                            String email = rs.getString(3);
                            assertEquals("CI_FAILURE".equals(cat), inApp, "Only CI_FAILURE in-app should be enabled");
                            assertEquals("OFF", email, "Email must remain OFF");
                        }
                        assertEquals(5, rows);
                    }
                }
            }
        }
    }

    private static long count(DataSource ds, String table) throws Exception {
        try (Connection c = ds.getConnection();
                PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
