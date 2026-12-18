package io.devflow.board.internal;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardAuditActorKind;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.internal.entity.BoardAuditEntity;
import io.devflow.common.event.DeletedUser;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Deterministic bijective mapping between raw {@code board_audit_events} columns and the 20 allowlisted
 * workspace audit actions (T-064). Strips {@code client_ip}, {@code correlation_id}, and {@code source_event_id}.
 */
final class BoardWorkspaceAuditProjector {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final ObjectMapper DEFAULT_MAPPER = new ObjectMapper();

    record RawActionKey(String resourceType, String action, String commentOperation) {}

    private static final Map<String, RawActionKey> ALLOWLIST_TO_RAW;
    private static final Map<RawActionKey, String> RAW_TO_ALLOWLIST;

    static {
        Map<String, RawActionKey> forward = new LinkedHashMap<>();
        forward.put("BOARD_CREATED", new RawActionKey("BOARD", "CREATE", null));
        forward.put("BOARD_UPDATED", new RawActionKey("BOARD", "UPDATE", null));
        forward.put("BOARD_ARCHIVED", new RawActionKey("BOARD", "ARCHIVE", null));
        forward.put("BOARD_RESTORED", new RawActionKey("BOARD", "RESTORE", null));
        forward.put("BOARD_DELETED", new RawActionKey("BOARD", "DELETE", null));

        forward.put("COLUMN_CREATED", new RawActionKey("COLUMN", "CREATE", null));
        forward.put("COLUMN_UPDATED", new RawActionKey("COLUMN", "UPDATE", null));
        forward.put("COLUMN_DELETED", new RawActionKey("COLUMN", "DELETE", null));
        forward.put("COLUMN_REORDERED", new RawActionKey("COLUMN", "REORDER", null));

        forward.put("TASK_CREATED", new RawActionKey("TASK", "CREATE", null));
        forward.put("TASK_UPDATED", new RawActionKey("TASK", "UPDATE", null));
        forward.put("TASK_ARCHIVED", new RawActionKey("TASK", "ARCHIVE", null));
        forward.put("TASK_RESTORED", new RawActionKey("TASK", "RESTORE", null));
        forward.put("TASK_DELETED", new RawActionKey("TASK", "DELETE", null));
        forward.put("TASK_REORDERED", new RawActionKey("TASK", "REORDER", null));
        forward.put("TASK_MOVED", new RawActionKey("TASK", "MOVE", null));
        forward.put("TASK_LINK_CREATED", new RawActionKey("TASK", "LINK_CREATED", null));
        forward.put("TASK_LINK_DELETED", new RawActionKey("TASK", "LINK_DELETED", null));
        forward.put("TASK_COMMENT_EDITED", new RawActionKey("TASK", "UPDATE", "EDIT"));
        forward.put("TASK_COMMENT_DELETED", new RawActionKey("TASK", "UPDATE", "DELETE"));

        Map<RawActionKey, String> reverse = new LinkedHashMap<>();
        forward.forEach((allowlisted, raw) -> reverse.put(raw, allowlisted));

        ALLOWLIST_TO_RAW = Map.copyOf(forward);
        RAW_TO_ALLOWLIST = Map.copyOf(reverse);
    }

    private BoardWorkspaceAuditProjector() {}

    static Optional<RawActionKey> toRawKey(String allowlistedAction) {
        if (allowlistedAction == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(ALLOWLIST_TO_RAW.get(allowlistedAction));
    }

    static Optional<BoardAuditProjectionItem> project(BoardAuditEntity entity, ObjectMapper mapper) {
        String allowlistedAction = RAW_TO_ALLOWLIST.get(new RawActionKey(
                entity.getResourceType(), entity.getAction(), entity.getCommentOperation()));
        if (allowlistedAction == null) {
            return Optional.empty();
        }
        BoardAuditActorKind actorKind;
        UUID actorId;
        if ("GIT".equalsIgnoreCase(entity.getCause()) || entity.getActorId() == null) {
            actorKind = BoardAuditActorKind.SYSTEM_GIT;
            actorId = null;
        } else if (DeletedUser.ID.equals(entity.getActorId())) {
            actorKind = BoardAuditActorKind.DELETED_USER;
            actorId = DeletedUser.ID;
        } else {
            actorKind = BoardAuditActorKind.USER;
            actorId = entity.getActorId();
        }
        return Optional.of(new BoardAuditProjectionItem(
                entity.getId(),
                allowlistedAction,
                entity.getResourceType(),
                entity.getResourceId(),
                actorKind,
                actorId,
                parseChangedFields(entity.getChangedFields(), mapper),
                entity.getCreatedAt()));
    }

    private static List<String> parseChangedFields(String raw, ObjectMapper mapper) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            ObjectMapper effective = mapper != null ? mapper : DEFAULT_MAPPER;
            List<String> parsed = effective.readValue(raw, STRING_LIST);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (Exception ex) {
            return List.of();
        }
    }
}
