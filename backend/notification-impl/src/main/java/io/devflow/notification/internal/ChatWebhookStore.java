package io.devflow.notification.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Persistence for workspace chat webhook destinations (T-063, V41 tables).
 *
 * <p>Design D5: {@code url_ciphertext} is written on create and on a URL rotation only. Every read
 * path selects the display columns plus {@code masked_url} and never the ciphertext, so a list or a
 * single destination response cannot carry the credential. Every statement is scoped by BOTH
 * {@code workspace_id} AND {@code id} (design D7 IDOR guard).
 */
@Repository
class ChatWebhookStore {
    /** Design D10: the per-workspace cap is enforced inside the service transaction. */
    static final int MAX_DESTINATIONS = 10;

    /** A destination as the API sees it: no ciphertext, no raw URL. */
    record Destination(UUID id, UUID workspaceId, String label, ChatWebhookPlatform platform, String maskedUrl,
            String host, int keyVersion, boolean enabled, List<ChatWebhookEventFamily> events, Instant createdAt,
            Instant updatedAt) {
    }

    /**
     * Stored state needed to decide a {@code PUT}: the display projection plus the ciphertext, which
     * only the service reads and never returns.
     */
    record Credential(UUID id, String label, ChatWebhookPlatform platform, String maskedUrl, String host,
            String ciphertext, int keyVersion, boolean enabled, List<ChatWebhookEventFamily> events) {
    }

    /** The columns every read path may select. */
    private static final String DISPLAY_COLUMNS = """
            id, workspace_id, label, platform, masked_url, host, url_key_version, enabled, created_at, updated_at
            """;

    private final JdbcTemplate jdbc;

    ChatWebhookStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<Destination> list(UUID workspaceId) {
        List<Destination> rows = jdbc.query("""
                SELECT %s FROM chat_webhook_destinations WHERE workspace_id = ?
                ORDER BY label ASC, id ASC
                """.formatted(DISPLAY_COLUMNS), ChatWebhookStore::destination, workspaceId);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<ChatWebhookEventFamily>> events = events(workspaceId,
                rows.stream().map(Destination::id).toList());
        List<Destination> result = new ArrayList<>(rows.size());
        for (Destination row : rows) {
            result.add(new Destination(row.id(), row.workspaceId(), row.label(), row.platform(), row.maskedUrl(),
                    row.host(), row.keyVersion(), row.enabled(),
                    events.getOrDefault(row.id(), List.of()), row.createdAt(), row.updatedAt()));
        }
        return List.copyOf(result);
    }

    Optional<Destination> find(UUID workspaceId, UUID id) {
        return jdbc.query("""
                SELECT %s FROM chat_webhook_destinations WHERE workspace_id = ? AND id = ?
                """.formatted(DISPLAY_COLUMNS), ChatWebhookStore::destination, workspaceId, id).stream()
                .findFirst()
                .map(row -> new Destination(row.id(), row.workspaceId(), row.label(), row.platform(), row.maskedUrl(),
                        row.host(), row.keyVersion(), row.enabled(),
                        events(workspaceId, List.of(row.id())).getOrDefault(row.id(), List.of()),
                        row.createdAt(), row.updatedAt()));
    }

    /**
     * Loads the stored credential for an update. This is the only statement that selects
     * {@code url_ciphertext}; the value never leaves the service.
     */
    Optional<Credential> findCredential(UUID workspaceId, UUID id) {
        return jdbc.query("""
                SELECT id, label, platform, masked_url, host, url_ciphertext, url_key_version, enabled
                FROM chat_webhook_destinations WHERE workspace_id = ? AND id = ?
                """, (ResultSet row, int index) -> new Credential(row.getObject("id", UUID.class),
                        row.getString("label"), platform(row.getString("platform")), row.getString("masked_url"),
                        row.getString("host"), row.getString("url_ciphertext"), row.getInt("url_key_version"),
                        row.getBoolean("enabled"), List.of()), workspaceId, id).stream().findFirst()
                .map(credential -> new Credential(credential.id(), credential.label(), credential.platform(),
                        credential.maskedUrl(), credential.host(), credential.ciphertext(), credential.keyVersion(),
                        credential.enabled(),
                        events(workspaceId, List.of(credential.id())).getOrDefault(credential.id(), List.of())));
    }

    int count(UUID workspaceId) {
        return jdbc.queryForObject("SELECT count(*) FROM chat_webhook_destinations WHERE workspace_id = ?",
                Integer.class, workspaceId);
    }

    boolean labelTaken(UUID workspaceId, String label, UUID exclude) {
        // Functional unique index (workspace_id, lower(label)); this check turns the race into a clean 400.
        Integer found = exclude == null
                ? jdbc.queryForObject("""
                        SELECT count(*) FROM chat_webhook_destinations
                        WHERE workspace_id = ? AND lower(label) = lower(?)
                        """, Integer.class, workspaceId, label)
                : jdbc.queryForObject("""
                        SELECT count(*) FROM chat_webhook_destinations
                        WHERE workspace_id = ? AND lower(label) = lower(?) AND id <> ?
                        """, Integer.class, workspaceId, label, exclude);
        return found != null && found > 0;
    }

    UUID insert(UUID id, UUID workspaceId, String label, ChatWebhookPlatform platform, String ciphertext,
            String maskedUrl, String host, int keyVersion, boolean enabled, UUID createdBy,
            List<ChatWebhookEventFamily> events) {
        try {
            jdbc.update("""
                    INSERT INTO chat_webhook_destinations
                        (id, workspace_id, label, platform, url_ciphertext, masked_url, host, url_key_version,
                         enabled, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, workspaceId, label, platform.name(), ciphertext, maskedUrl, host, keyVersion, enabled,
                    createdBy);
        } catch (DuplicateKeyException ex) {
            throw duplicateLabel();
        }
        replaceEvents(id, events);
        return id;
    }

    /** Updates metadata only; the stored ciphertext and mask are untouched (design D5). */
    void updateMetadata(UUID workspaceId, UUID id, String label, ChatWebhookPlatform platform, boolean enabled,
            List<ChatWebhookEventFamily> events) {
        try {
            jdbc.update("""
                    UPDATE chat_webhook_destinations
                    SET label = ?, platform = ?, enabled = ?, updated_at = CURRENT_TIMESTAMP, version = version + 1
                    WHERE workspace_id = ? AND id = ?
                    """, label, platform.name(), enabled, workspaceId, id);
        } catch (DuplicateKeyException ex) {
            throw duplicateLabel();
        }
        replaceEvents(id, events);
    }

    /** Replaces the credential and the display projection together (URL rotation). */
    void updateCredential(UUID workspaceId, UUID id, String label, ChatWebhookPlatform platform, String ciphertext,
            String maskedUrl, String host, int keyVersion, boolean enabled, List<ChatWebhookEventFamily> events) {
        try {
            jdbc.update("""
                    UPDATE chat_webhook_destinations
                    SET label = ?, platform = ?, url_ciphertext = ?, masked_url = ?, host = ?, url_key_version = ?,
                        enabled = ?, updated_at = CURRENT_TIMESTAMP, version = version + 1
                    WHERE workspace_id = ? AND id = ?
                    """, label, platform.name(), ciphertext, maskedUrl, host, keyVersion, enabled, workspaceId, id);
        } catch (DuplicateKeyException ex) {
            throw duplicateLabel();
        }
        replaceEvents(id, events);
    }

    boolean delete(UUID workspaceId, UUID id) {
        jdbc.update("""
                DELETE FROM chat_webhook_destination_events
                WHERE destination_id = ?
                  AND EXISTS (SELECT 1 FROM chat_webhook_destinations WHERE id = ? AND workspace_id = ?)
                """, id, id, workspaceId);
        return jdbc.update("DELETE FROM chat_webhook_destinations WHERE workspace_id = ? AND id = ?",
                workspaceId, id) == 1;
    }

    private void replaceEvents(UUID id, List<ChatWebhookEventFamily> events) {
        jdbc.update("DELETE FROM chat_webhook_destination_events WHERE destination_id = ?", id);
        for (ChatWebhookEventFamily family : events) {
            jdbc.update("""
                    INSERT INTO chat_webhook_destination_events (destination_id, event_type) VALUES (?, ?)
                    """, id, family.name());
        }
    }

    private Map<UUID, List<ChatWebhookEventFamily>> events(UUID workspaceId, List<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        var placeholders = String.join(", ", ids.stream().map(ignored -> "?").toList());
        Object[] args = new Object[ids.size() + 1];
        args[0] = workspaceId;
        for (int index = 0; index < ids.size(); index++) {
            args[index + 1] = ids.get(index);
        }
        Map<UUID, List<ChatWebhookEventFamily>> grouped = new LinkedHashMap<>();
        jdbc.query("""
                SELECT e.destination_id, e.event_type FROM chat_webhook_destination_events e
                JOIN chat_webhook_destinations d ON d.id = e.destination_id
                WHERE d.workspace_id = ? AND e.destination_id IN (%s)
                ORDER BY e.event_type ASC
                """.formatted(placeholders), row -> {
            UUID destinationId = row.getObject("destination_id", UUID.class);
            ChatWebhookEventFamily.of(row.getString("event_type"))
                    .ifPresent(family -> grouped.computeIfAbsent(destinationId, ignored -> new ArrayList<>())
                            .add(family));
        }, args);
        Map<UUID, List<ChatWebhookEventFamily>> result = new LinkedHashMap<>();
        grouped.forEach((key, value) -> result.put(key, List.copyOf(value)));
        return Map.copyOf(result);
    }

    private static Destination destination(ResultSet row, int index) throws SQLException {
        return new Destination(row.getObject("id", UUID.class), row.getObject("workspace_id", UUID.class),
                row.getString("label"), platform(row.getString("platform")), row.getString("masked_url"),
                row.getString("host"), row.getInt("url_key_version"), row.getBoolean("enabled"), List.of(),
                instant(row, "created_at"), instant(row, "updated_at"));
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, java.time.OffsetDateTime.class);
        return value == null ? Instant.EPOCH : value.toInstant();
    }

    private static ChatWebhookPlatform platform(String stored) {
        return ChatWebhookPlatform.of(stored).orElseThrow(() -> new IllegalStateException(
                "Stored chat webhook platform is not supported."));
    }

    private static ChatWebhookException duplicateLabel() {
        return new ChatWebhookException(400, ChatWebhookException.INVALID_REQUEST,
                "A destination with this label already exists in this workspace.",
                Map.of("label", "A destination with this label already exists in this workspace."));
    }
}
