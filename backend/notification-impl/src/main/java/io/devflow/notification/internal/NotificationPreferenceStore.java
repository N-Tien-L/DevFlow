package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationPreferences;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.Channel;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class NotificationPreferenceStore {
    static final ZoneId DEFAULT_ZONE = ZoneId.of("UTC");
    static final LocalTime DEFAULT_TIME = LocalTime.of(8, 0);
    static final Channel DEFAULT_CHANNEL = new Channel(true, EmailMode.OFF);

    private final JdbcTemplate jdbc;

    NotificationPreferenceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    enum Scope { BOARD, TASK }

    record MuteTarget(UUID workspaceId, Scope scope, UUID targetId) {}

    record Schedule(UUID userId, long version, ZoneId zone, LocalTime time, Instant cutoff, Instant nextDue) {}

    static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    Schedule lock(UUID userId) {
        jdbc.update("""
                INSERT INTO notification_preferences (user_id, version, zone_id, digest_time)
                VALUES (?, 0, 'UTC', '08:00') ON CONFLICT DO NOTHING
                """, userId);
        return jdbc.query("""
                SELECT * FROM notification_preferences WHERE user_id = ? FOR UPDATE
                """, NotificationPreferenceStore::schedule, userId).getFirst();
    }

    Optional<Schedule> findSchedule(UUID userId) {
        return jdbc.query("SELECT * FROM notification_preferences WHERE user_id = ?",
                NotificationPreferenceStore::schedule, userId).stream().findFirst();
    }

    Optional<Schedule> lockNextDue(Instant now) {
        return jdbc.query("""
                SELECT * FROM notification_preferences WHERE next_due_at <= ?
                    AND (digest_retry_after IS NULL OR digest_retry_after <= ?)
                ORDER BY next_due_at, user_id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, NotificationPreferenceStore::schedule, timestamp(now), timestamp(now)).stream().findFirst();
    }

    private static Schedule schedule(ResultSet row, int index) throws SQLException {
        return new Schedule(row.getObject("user_id", UUID.class), row.getLong("version"),
                ZoneId.of(row.getString("zone_id")), row.getObject("digest_time", LocalTime.class),
                instant(row, "digest_cutoff_at"), instant(row, "next_due_at"));
    }

    Map<Category, Channel> channels(UUID userId) {
        Map<Category, Channel> channels = new EnumMap<>(Category.class);
        for (Category category : Category.values()) {
            channels.put(category, DEFAULT_CHANNEL);
        }
        jdbc.query("""
                SELECT category, in_app, email_mode FROM notification_channels WHERE user_id = ?
                """, row -> {
            channels.put(Category.valueOf(row.getString("category")), channel(row));
        }, userId);
        return Map.copyOf(channels);
    }

    Channel channel(UUID userId, Category category) {
        return jdbc.query("""
                SELECT in_app, email_mode FROM notification_channels WHERE user_id = ? AND category = ?
                """, (row, index) -> channel(row), userId, category.name()).stream()
                .findFirst().orElse(DEFAULT_CHANNEL);
    }

    private static Channel channel(ResultSet row) throws SQLException {
        return new Channel(row.getBoolean("in_app"), EmailMode.valueOf(row.getString("email_mode")));
    }

    void save(Schedule schedule, NotificationPreferences preferences, Instant cutoff, Instant nextDue) {
        UUID user = schedule.userId();
        jdbc.update("""
                UPDATE notification_preferences SET version = ?, zone_id = ?, digest_time = ?,
                    digest_cutoff_at = ?, next_due_at = ?, digest_retry_after = NULL WHERE user_id = ?
                """, preferences.version(), preferences.zoneId(), LocalTime.parse(preferences.digestTime()),
                timestamp(cutoff), timestamp(nextDue), user);
        jdbc.update("DELETE FROM notification_channels WHERE user_id = ?", user);
        List<Object[]> rows = preferences.channels().entrySet().stream()
                .map(entry -> new Object[]{user, entry.getKey().name(), entry.getValue().inApp(),
                        entry.getValue().email().name()})
                .toList();
        jdbc.batchUpdate("""
                INSERT INTO notification_channels (user_id, category, in_app, email_mode) VALUES (?, ?, ?, ?)
                """, rows);
    }

    void advance(UUID userId, Instant cutoff, Instant nextDue) {
        jdbc.update("""
                UPDATE notification_preferences SET digest_cutoff_at = ?, next_due_at = ?, digest_retry_after = NULL
                WHERE user_id = ?
                """, timestamp(cutoff), timestamp(nextDue), userId);
    }

    boolean defer(Schedule schedule, Instant retryAt) {
        return jdbc.update("""
                UPDATE notification_preferences SET digest_retry_after = ?
                WHERE user_id = ? AND version = ? AND next_due_at = ?
                    AND (digest_retry_after IS NULL OR digest_retry_after < ?)
                """, timestamp(retryAt), schedule.userId(), schedule.version(), timestamp(schedule.nextDue()),
                timestamp(retryAt)) == 1;
    }

    boolean muted(UUID user, MuteTarget target) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM notification_mutes
                    WHERE user_id = ? AND workspace_id = ? AND scope = ? AND target_id = ?)
                """, Boolean.class, user, target.workspaceId(), target.scope().name(), target.targetId()));
    }

    boolean muted(UUID user, UUID workspace, UUID board, UUID task) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM notification_mutes
                    WHERE user_id = ? AND workspace_id = ? AND
                        ((scope = 'BOARD' AND target_id = ?) OR (scope = 'TASK' AND target_id = ?)))
                """, Boolean.class, user, workspace, board, task));
    }

    Set<MuteTarget> matchingMutes(UUID user, Set<UUID> targets) {
        if (targets.isEmpty()) return Set.of();
        return Set.copyOf(new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT workspace_id, scope, target_id FROM notification_mutes
                WHERE user_id = :user AND target_id IN (:targets)
                """, Map.of("user", user, "targets", targets), (row, index) -> new MuteTarget(
                row.getObject("workspace_id", UUID.class), Scope.valueOf(row.getString("scope")),
                row.getObject("target_id", UUID.class))));
    }

    void setMuted(UUID user, MuteTarget target, boolean muted, Instant now) {
        if (muted) {
            jdbc.update("""
                    INSERT INTO notification_mutes (user_id, workspace_id, scope, target_id, created_at)
                    VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """, user, target.workspaceId(), target.scope().name(), target.targetId(), timestamp(now));
        } else {
            jdbc.update("""
                    DELETE FROM notification_mutes WHERE user_id = ? AND workspace_id = ? AND scope = ? AND target_id = ?
                    """, user, target.workspaceId(), target.scope().name(), target.targetId());
        }
    }
}
