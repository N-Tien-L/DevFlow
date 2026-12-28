package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationMuteEntry;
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
import java.time.format.DateTimeFormatter;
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
    static final boolean DEFAULT_PUSH_ENABLED = true;
    static final boolean DEFAULT_QUIET_HOURS_ENABLED = false;
    static final LocalTime DEFAULT_QUIET_HOURS_START = LocalTime.of(22, 0);
    static final LocalTime DEFAULT_QUIET_HOURS_END = LocalTime.of(7, 0);
    static final boolean DEFAULT_CRITICAL_BYPASS_ENABLED = true;
    static final String DEFAULT_EMAIL_LANGUAGE = "vi";
    static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    static final Channel DEFAULT_CHANNEL = new Channel(true, EmailMode.OFF);

    private final JdbcTemplate jdbc;

    NotificationPreferenceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    enum Scope { WORKSPACE, BOARD, TASK }

    record MuteTarget(UUID workspaceId, Scope scope, UUID targetId) {}

    record PushSettings(ZoneId zone, boolean pushEnabled, boolean quietHoursEnabled,
            LocalTime quietHoursStart, LocalTime quietHoursEnd, boolean criticalBypassEnabled,
            Instant snoozeUntil) {
        static PushSettings defaults() {
            return new PushSettings(DEFAULT_ZONE, DEFAULT_PUSH_ENABLED, DEFAULT_QUIET_HOURS_ENABLED,
                    DEFAULT_QUIET_HOURS_START, DEFAULT_QUIET_HOURS_END, DEFAULT_CRITICAL_BYPASS_ENABLED, null);
        }
    }

    record Schedule(UUID userId, long version, ZoneId zone, LocalTime time, Instant cutoff, Instant nextDue,
            boolean pushEnabled, boolean quietHoursEnabled, LocalTime quietHoursStart, LocalTime quietHoursEnd,
            boolean criticalBypassEnabled, Instant snoozeUntil, String emailLanguage) {
        Schedule(UUID userId, long version, ZoneId zone, LocalTime time, Instant cutoff, Instant nextDue) {
            this(userId, version, zone, time, cutoff, nextDue, DEFAULT_PUSH_ENABLED,
                    DEFAULT_QUIET_HOURS_ENABLED, DEFAULT_QUIET_HOURS_START, DEFAULT_QUIET_HOURS_END,
                    DEFAULT_CRITICAL_BYPASS_ENABLED, null, DEFAULT_EMAIL_LANGUAGE);
        }
    }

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
        return nextDue(now, "FOR UPDATE SKIP LOCKED");
    }

    /** Only a hint: another run may take the same schedule until {@link #lockNextDue} locks it. */
    Optional<Schedule> nextDue(Instant now) {
        return nextDue(now, "");
    }

    private Optional<Schedule> nextDue(Instant now, String locking) {
        return jdbc.query("""
                SELECT * FROM notification_preferences WHERE next_due_at <= ?
                    AND (digest_retry_after IS NULL OR digest_retry_after <= ?)
                ORDER BY next_due_at, user_id LIMIT 1 %s
                """.formatted(locking), NotificationPreferenceStore::schedule, timestamp(now), timestamp(now)).stream().findFirst();
    }

    PushSettings findPushSettings(UUID userId) {
        return jdbc.query("""
                SELECT zone_id, push_enabled, quiet_hours_enabled, quiet_hours_start, quiet_hours_end,
                    critical_bypass_enabled, snooze_until
                FROM notification_preferences WHERE user_id = ?
                """, (row, index) -> {
            LocalTime quietStart = row.getObject("quiet_hours_start", LocalTime.class);
            LocalTime quietEnd = row.getObject("quiet_hours_end", LocalTime.class);
            return new PushSettings(
                    ZoneId.of(row.getString("zone_id")),
                    row.getBoolean("push_enabled"),
                    row.getBoolean("quiet_hours_enabled"),
                    quietStart != null ? quietStart : DEFAULT_QUIET_HOURS_START,
                    quietEnd != null ? quietEnd : DEFAULT_QUIET_HOURS_END,
                    row.getBoolean("critical_bypass_enabled"),
                    instant(row, "snooze_until"));
        }, userId).stream().findFirst().orElseGet(PushSettings::defaults);
    }

    private static Schedule schedule(ResultSet row, int index) throws SQLException {
        LocalTime quietStart = row.getObject("quiet_hours_start", LocalTime.class);
        LocalTime quietEnd = row.getObject("quiet_hours_end", LocalTime.class);
        return new Schedule(row.getObject("user_id", UUID.class), row.getLong("version"),
                ZoneId.of(row.getString("zone_id")), row.getObject("digest_time", LocalTime.class),
                instant(row, "digest_cutoff_at"), instant(row, "next_due_at"),
                row.getBoolean("push_enabled"), row.getBoolean("quiet_hours_enabled"),
                quietStart != null ? quietStart : DEFAULT_QUIET_HOURS_START,
                quietEnd != null ? quietEnd : DEFAULT_QUIET_HOURS_END,
                row.getBoolean("critical_bypass_enabled"),
                instant(row, "snooze_until"), row.getString("email_language"));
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
                    digest_cutoff_at = ?, next_due_at = ?, digest_retry_after = NULL,
                    push_enabled = ?, quiet_hours_enabled = ?, quiet_hours_start = ?, quiet_hours_end = ?,
                    critical_bypass_enabled = ?, snooze_until = ?, email_language = ?
                WHERE user_id = ?
                """, preferences.version(), preferences.zoneId(), LocalTime.parse(preferences.digestTime()),
                timestamp(cutoff), timestamp(nextDue),
                preferences.pushEnabled(), preferences.quietHoursEnabled(),
                LocalTime.parse(preferences.quietHoursStart()), LocalTime.parse(preferences.quietHoursEnd()),
                preferences.criticalBypassEnabled(), timestamp(preferences.snoozeUntil()),
                preferences.emailLanguage(), user);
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
                        ((scope = 'WORKSPACE' AND target_id = ?)
                         OR (scope = 'BOARD' AND target_id = ?)
                         OR (scope = 'TASK' AND target_id = ?)))
                """, Boolean.class, user, workspace, workspace, board, task));
    }

    List<NotificationMuteEntry> listMutes(UUID user, UUID workspaceId) {
        if (workspaceId == null) {
            return jdbc.query("""
                    SELECT workspace_id, scope, target_id, created_at FROM notification_mutes
                    WHERE user_id = ? ORDER BY created_at DESC, workspace_id, scope, target_id
                    """, NotificationPreferenceStore::muteEntry, user);
        }
        return jdbc.query("""
                SELECT workspace_id, scope, target_id, created_at FROM notification_mutes
                WHERE user_id = ? AND workspace_id = ? ORDER BY created_at DESC, workspace_id, scope, target_id
                """, NotificationPreferenceStore::muteEntry, user, workspaceId);
    }

    private static NotificationMuteEntry muteEntry(ResultSet row, int index) throws SQLException {
        return new NotificationMuteEntry(row.getObject("workspace_id", UUID.class), row.getString("scope"),
                row.getObject("target_id", UUID.class), instant(row, "created_at"));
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
