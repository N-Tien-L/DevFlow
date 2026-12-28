package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import org.hamcrest.Matchers;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.TaskAssignedEvent;
import io.devflow.common.event.TaskCommentedEvent;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
        "devflow.notification.email.enabled=false",
        "devflow.notification.push.enabled=false",
        "devflow.notification.push.max-devices-per-user=3",
        "devflow.notification.push.revoked-retention-days=30"
})
@AutoConfigureMockMvc
class NotificationPushAndDndPostgresIntegrationTest extends SharedPostgresDatabase {
    private static final String API = "/api/v1/notifications";
    private static final Instant START = Instant.parse("2026-12-20T10:00:00Z");
    private static final AtomicReference<Instant> NOW = new AtomicReference<>(START);
    static final Database DB = newPostgresDatabase();

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtTokenProvider tokens;
    @Autowired ApplicationEventPublisher events;
    @Autowired NotificationDeviceCleanup deviceCleanup;
    @Autowired NotificationEmailCleanup emailCleanup;

    private UUID user;
    private UUID otherUser;
    private UUID workspace;
    private UUID board;
    private UUID task;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @TestConfiguration
    static class TestClock {
        @Bean
        @Primary
        Clock pushTestClock() {
            return mutableClock(ZoneOffset.UTC);
        }

        private Clock mutableClock(ZoneId zone) {
            return new Clock() {
                @Override public ZoneId getZone() { return zone; }
                @Override public Clock withZone(ZoneId other) { return mutableClock(other); }
                @Override public Instant instant() { return NOW.get(); }
            };
        }
    }

    @BeforeEach
    void seed() {
        NOW.set(START);
        jdbc.update("DELETE FROM notification_device_tokens");
        jdbc.update("DELETE FROM notifications");
        jdbc.update("DELETE FROM notification_mutes");
        jdbc.update("DELETE FROM notification_email_outbox");
        jdbc.update("DELETE FROM notification_digest_runs");
        jdbc.update("DELETE FROM notification_receipts");
        jdbc.update("DELETE FROM notification_preferences");

        user = createUser();
        otherUser = createUser();
        workspace = jdbc.queryForObject("""
                INSERT INTO workspaces(name, slug, owner_id) VALUES ('M-003 test', ?, ?) RETURNING id
                """, UUID.class, "m003-" + user, otherUser);
        jdbc.update("""
                INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER'), (?, ?, 'MEMBER')
                """, workspace, user, workspace, otherUser);
        board = jdbc.queryForObject("INSERT INTO boards(workspace_id, name) VALUES (?, 'Main') RETURNING id",
                UUID.class, workspace);
        UUID column = jdbc.queryForObject("""
                INSERT INTO columns(board_id, name, position, status_category) VALUES (?, 'Todo', 0, 'TODO') RETURNING id
                """, UUID.class, board);
        task = jdbc.queryForObject("""
                INSERT INTO tasks(column_id, title, position, assignee_id) VALUES (?, 'Push Task', 0, ?) RETURNING id
                """, UUID.class, column, user);
    }

    @Test
    void deviceTokenLifecycleUpsertSharedDeviceTransferCapEvictionIdorAndCleanup() throws Exception {
        String token1 = "ExponentPushToken[deviceTokenOne00001]";
        String token2 = "ExponentPushToken[deviceTokenTwo00002]";
        String token3 = "ExponentPushToken[deviceTokenThree003]";
        String token4 = "ExponentPushToken[deviceTokenFour0004]";

        // Invalid token format, platform, and unknown field rejected with 400.
        mvc.perform(post(API + "/devices").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"token":"bad-token","platform":"IOS","deviceName":"iPhone"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_REQUEST"))
                .andExpect(jsonPath("$.errors.token").isString());
        mvc.perform(post(API + "/devices").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"token":"%s","platform":"WEB"}
                                """.formatted(token1)))
                .andExpect(status().isBadRequest());
        mvc.perform(post(API + "/devices").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"token":"%s","platform":"IOS","userId":"%s"}
                                """.formatted(token1, otherUser)))
                .andExpect(status().isBadRequest());

        // Register token1 for user; response masks raw token.
        MvcResult first = mvc.perform(post(API + "/devices").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"token":"%s","platform":"IOS","deviceName":"  iPhone <b>16</b>  "}
                                """.formatted(token1)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.platform").value("IOS"))
                .andExpect(jsonPath("$.deviceName").value("iPhone b 16 /b"))
                .andExpect(jsonPath("$.tokenPreview").value("ExponentPushToken[...0001]"))
                .andReturn();
        assertThat(first.getResponse().getContentAsString()).doesNotContain(token1);
        UUID device1Id = UUID.fromString(JsonPath.read(first.getResponse().getContentAsString(), "$.id"));

        // Upsert updates lastSeenAt and deviceName without duplicating row.
        NOW.set(START.plusSeconds(60));
        mvc.perform(post(API + "/devices").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"token":"%s","platform":"IOS","deviceName":"iPhone Pro"}
                                """.formatted(token1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(device1Id.toString()))
                .andExpect(jsonPath("$.deviceName").value("iPhone Pro"));

        // Register 3 more tokens so max-devices-per-user (3) evicts the oldest active row (token1).
        NOW.set(START.plusSeconds(120));
        registerDevice(user, token2, "ANDROID", "Pixel");
        NOW.set(START.plusSeconds(180));
        registerDevice(user, token3, "IOS", "iPad");
        NOW.set(START.plusSeconds(240));
        registerDevice(user, token4, "ANDROID", "Tablet");

        mvc.perform(get(API + "/devices").header("Authorization", bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].tokenPreview").value("ExponentPushToken[...0004]"))
                .andExpect(jsonPath("$[2].tokenPreview").value("ExponentPushToken[...0002]"));

        // Shared physical device switches from user -> otherUser: user's active token4 is revoked.
        NOW.set(START.plusSeconds(300));
        MvcResult transferred = mvc.perform(post(API + "/devices").header("Authorization", bearer(otherUser))
                        .contentType("application/json")
                        .content("""
                                {"token":"%s","platform":"ANDROID","deviceName":"Shared Tablet"}
                                """.formatted(token4)))
                .andExpect(status().isOk())
                .andReturn();
        UUID otherDeviceId = UUID.fromString(JsonPath.read(transferred.getResponse().getContentAsString(), "$.id"));

        mvc.perform(get(API + "/devices").header("Authorization", bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        // Anti-IDOR: user cannot delete otherUser's device.
        mvc.perform(delete(API + "/devices/{deviceId}", otherDeviceId).header("Authorization", bearer(user)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DEVICE_NOT_FOUND"));

        // Owner deletes own device; repeat delete returns 404 DEVICE_NOT_FOUND.
        mvc.perform(delete(API + "/devices/{deviceId}", otherDeviceId).header("Authorization", bearer(otherUser)))
                .andExpect(status().isNoContent());
        mvc.perform(delete(API + "/devices/{deviceId}", otherDeviceId).header("Authorization", bearer(otherUser)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DEVICE_NOT_FOUND"));

        // Cleanup purges only revoked rows older than 30 days.
        jdbc.update("UPDATE notification_device_tokens SET revoked_at = ? WHERE user_id = ? AND token = ?",
                OffsetDateTime.ofInstant(START.minus(Duration.ofDays(31)), ZoneOffset.UTC), user, token1);
        deviceCleanup.purgeRevoked();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_device_tokens WHERE user_id = ? AND token = ?",
                Long.class, user, token1)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_device_tokens WHERE id = ?",
                Long.class, otherDeviceId)).isOne();
    }

    @Test
    void preferencesRemainBackwardCompatibleAndValidateQuietHoursAndSnooze() throws Exception {
        // Default values returned before any row exists.
        mvc.perform(get(API + "/preferences").header("Authorization", bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pushEnabled").value(true))
                .andExpect(jsonPath("$.quietHoursEnabled").value(false))
                .andExpect(jsonPath("$.emailLanguage").value("vi"))
                .andExpect(jsonPath("$.quietHoursStart").value("22:00"))
                .andExpect(jsonPath("$.quietHoursEnd").value("07:00"))
                .andExpect(jsonPath("$.criticalBypassEnabled").value(true))
                .andExpect(jsonPath("$.snoozeUntil").value(Matchers.nullValue()));

        // Reject quietHoursStart == quietHoursEnd when quietHoursEnabled=true.
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content(fullPrefs(0, false, true, "08:00", "08:00", false, null, false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_REQUEST"));

        // Reject snoozeUntil more than 30 days in the future.
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content(fullPrefs(0, true, false, "22:00", "07:00", true,
                                START.plus(Duration.ofDays(31)), false)))
                .andExpect(status().isBadRequest());

        // Full update persists all push/DND settings.
        Instant snooze = START.plusSeconds(7200);
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content(fullPrefs(0, false, true, "23:00", "06:30", false, snooze, false)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.pushEnabled").value(false))
                .andExpect(jsonPath("$.quietHoursEnabled").value(true))
                .andExpect(jsonPath("$.quietHoursStart").value("23:00"))
                .andExpect(jsonPath("$.quietHoursEnd").value("06:30"))
                .andExpect(jsonPath("$.criticalBypassEnabled").value(false))
                .andExpect(jsonPath("$.snoozeUntil").value(snooze.toString()));

        jdbc.update("UPDATE notification_preferences SET email_language = 'en' WHERE user_id = ?", user);
        // Legacy 4-field SPA PUT preserves all 6 push/DND fields unchanged.
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content(legacyFourFieldPrefs(1, "Asia/Ho_Chi_Minh")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.zoneId").value("Asia/Ho_Chi_Minh"))
                .andExpect(jsonPath("$.emailLanguage").value("en"))
                .andExpect(jsonPath("$.pushEnabled").value(false))
                .andExpect(jsonPath("$.quietHoursEnabled").value(true))
                .andExpect(jsonPath("$.quietHoursStart").value("23:00"))
                .andExpect(jsonPath("$.quietHoursEnd").value("06:30"))
                .andExpect(jsonPath("$.criticalBypassEnabled").value(false))
                .andExpect(jsonPath("$.snoozeUntil").value(snooze.toString()));

        // clearSnooze=true clears snooze_until while preserving other push/DND fields.
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content(fullPrefs(2, null, null, null, null, null, null, true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3))
                .andExpect(jsonPath("$.pushEnabled").value(false))
                .andExpect(jsonPath("$.quietHoursEnabled").value(true))
                .andExpect(jsonPath("$.snoozeUntil").value(Matchers.nullValue()));
    }

    @Test
    void hardDeleteNotificationPreservesReceiptsAndBlocksIdor() throws Exception {
        var event = new TaskAssignedEvent(UUID.randomUUID(), workspace, board, task, user, otherUser,
                UUID.randomUUID(), START);
        events.publishEvent(event);

        UUID notifId = jdbc.queryForObject(
                "SELECT id FROM notifications WHERE recipient_id = ? AND event_id = ?",
                UUID.class, user, event.eventId());
        mvc.perform(get(API + "/unread-count").header("Authorization", bearer(user)))
                .andExpect(jsonPath("$.count").value(1));

        // Other user cannot delete caller's notification.
        mvc.perform(delete(API + "/{id}", notifId).header("Authorization", bearer(otherUser)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));

        // Owner deletes; unread count drops to 0; receipt remains so event replay does not recreate row.
        mvc.perform(delete(API + "/{id}", notifId).header("Authorization", bearer(user)))
                .andExpect(status().isNoContent());
        mvc.perform(get(API + "/unread-count").header("Authorization", bearer(user)))
                .andExpect(jsonPath("$.count").value(0));
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_receipts WHERE event_id = ? AND recipient_id = ?",
                Long.class, event.eventId(), user)).isOne();

        events.publishEvent(event);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE recipient_id = ? AND event_id = ?",
                Long.class, user, event.eventId())).isZero();

        mvc.perform(delete(API + "/{id}", notifId).header("Authorization", bearer(user)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
    }

    @Test
    void workspaceMuteInheritsToBoardAndTaskSuppressesDigestAndHandlesOrphanCleanup() throws Exception {
        // targetId != workspaceId rejected with 400.
        mvc.perform(post(API + "/mute").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"workspaceId":"%s","scope":"WORKSPACE","targetId":"%s","muted":true}
                                """.formatted(workspace, board)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_NOTIFICATION_REQUEST"));

        // Non-member rejected with 404.
        UUID outsider = createUser();
        mvc.perform(post(API + "/mute").header("Authorization", bearer(outsider))
                        .contentType("application/json")
                        .content("""
                                {"workspaceId":"%s","scope":"WORKSPACE","targetId":"%s","muted":true}
                                """.formatted(workspace, workspace)))
                .andExpect(status().isNotFound());

        // Enable DAILY email for MENTION so we can prove digest preview honors workspace mutes.
        mvc.perform(put(API + "/preferences").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content(dailyMentionPrefs(0)))
                .andExpect(status().isOk());
        UUID commentId = UUID.randomUUID();
        events.publishEvent(new TaskCommentedEvent(task, board, workspace, "M-003", commentId, commentId,
                otherUser, user, List.of(user), "Check this", START));

        // Insert WORKSPACE mute directly first to test NotificationEmailEligibility.currentBoards filtering.
        jdbc.update("""
                INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id, created_at)
                VALUES (?, ?, 'WORKSPACE', ?, ?)
                """, user, workspace, workspace, OffsetDateTime.ofInstant(START, ZoneOffset.UTC));
        NOW.set(Instant.parse("2026-12-21T09:00:00Z"));
        mvc.perform(get(API + "/digest/preview").header("Authorization", bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));

        // POST /mute cancels pending outbox items for the workspace.
        NOW.set(START);
        mvc.perform(post(API + "/mute").header("Authorization", bearer(user))
                        .contentType("application/json")
                        .content("""
                                {"workspaceId":"%s","scope":"WORKSPACE","targetId":"%s","muted":true}
                                """.formatted(workspace, workspace)))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_email_outbox WHERE recipient_id = ? AND status = 'CANCELLED'",
                Long.class, user)).isOne();

        // BOARD and TASK inherit WORKSPACE mute; GET /mutes lists it.
        mvc.perform(get(API + "/mute").header("Authorization", bearer(user))
                        .param("workspaceId", workspace.toString())
                        .param("scope", "BOARD").param("targetId", board.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.muted").value(false))
                .andExpect(jsonPath("$.effectiveMuted").value(true));
        mvc.perform(get(API + "/mute").header("Authorization", bearer(user))
                        .param("workspaceId", workspace.toString())
                        .param("scope", "TASK").param("targetId", task.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.muted").value(false))
                .andExpect(jsonPath("$.effectiveMuted").value(true));
        mvc.perform(get(API + "/mutes").header("Authorization", bearer(user))
                        .param("workspaceId", workspace.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].scope").value("WORKSPACE"))
                .andExpect(jsonPath("$[0].targetId").value(workspace.toString()));

        // Orphan cleanup keeps WORKSPACE mute while user is still a member (does NOT misclassify as BOARD).
        emailCleanup.removeOrphans();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_mutes WHERE user_id = ? AND scope = 'WORKSPACE'",
                Long.class, user)).isOne();

        // Once user leaves workspace, orphan cleanup removes the stale WORKSPACE mute.
        jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, user);
        emailCleanup.removeOrphans();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM notification_mutes WHERE user_id = ? AND scope = 'WORKSPACE'",
                Long.class, user)).isZero();
    }

    private void registerDevice(UUID userId, String token, String platform, String name) throws Exception {
        mvc.perform(post(API + "/devices").header("Authorization", bearer(userId))
                        .contentType("application/json")
                        .content("""
                                {"token":"%s","platform":"%s","deviceName":"%s"}
                                """.formatted(token, platform, name)))
                .andExpect(status().isOk());
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@example.test", 0);
    }

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users (id, email, full_name, password_hash, status, email_verified_at)
                VALUES (?, ?, 'Push Test', 'fixture', 'ACTIVE', ?)
                """, id, id + "@example.test", OffsetDateTime.ofInstant(START, ZoneOffset.UTC));
        return id;
    }

    private static String legacyFourFieldPrefs(long version, String zoneId) {
        return """
                {"version":%d,"zoneId":"%s","digestTime":"08:00","channels":{
                  "ASSIGNMENT":{"inApp":true,"email":"OFF"},
                  "COMMENT":{"inApp":true,"email":"OFF"},
                  "MENTION":{"inApp":true,"email":"OFF"},
                  "CI_FAILURE":{"inApp":true,"email":"OFF"},
                  "DEADLINE_RISK":{"inApp":true,"email":"OFF"}
                }}
                """.formatted(version, zoneId);
    }

    private static String dailyMentionPrefs(long version) {
        return """
                {"version":%d,"zoneId":"UTC","digestTime":"08:00","channels":{
                  "ASSIGNMENT":{"inApp":true,"email":"OFF"},
                  "COMMENT":{"inApp":true,"email":"OFF"},
                  "MENTION":{"inApp":true,"email":"DAILY"},
                  "CI_FAILURE":{"inApp":true,"email":"OFF"},
                  "DEADLINE_RISK":{"inApp":true,"email":"OFF"}
                }}
                """.formatted(version);
    }

    private static String fullPrefs(long version, Boolean pushEnabled, Boolean quietEnabled,
            String quietStart, String quietEnd, Boolean criticalBypass, Instant snoozeUntil, boolean clearSnooze) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"version\":").append(version)
                .append(",\"zoneId\":\"UTC\",\"digestTime\":\"08:00\",\"channels\":{")
                .append("\"ASSIGNMENT\":{\"inApp\":true,\"email\":\"OFF\"},")
                .append("\"COMMENT\":{\"inApp\":true,\"email\":\"OFF\"},")
                .append("\"MENTION\":{\"inApp\":true,\"email\":\"OFF\"},")
                .append("\"CI_FAILURE\":{\"inApp\":true,\"email\":\"OFF\"},")
                .append("\"DEADLINE_RISK\":{\"inApp\":true,\"email\":\"OFF\"}}");
        if (pushEnabled != null) sb.append(",\"pushEnabled\":").append(pushEnabled);
        if (quietEnabled != null) sb.append(",\"quietHoursEnabled\":").append(quietEnabled);
        if (quietStart != null) sb.append(",\"quietHoursStart\":\"").append(quietStart).append("\"");
        if (quietEnd != null) sb.append(",\"quietHoursEnd\":\"").append(quietEnd).append("\"");
        if (criticalBypass != null) sb.append(",\"criticalBypassEnabled\":").append(criticalBypass);
        if (snoozeUntil != null) sb.append(",\"snoozeUntil\":\"").append(snoozeUntil).append("\"");
        if (clearSnooze) sb.append(",\"clearSnooze\":true");
        sb.append("}");
        return sb.toString();
    }
}
