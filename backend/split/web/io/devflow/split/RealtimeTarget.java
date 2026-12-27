package io.devflow.split;

import java.util.UUID;
import java.util.regex.Pattern;

/** Canonical target shared by the gateway and private relay publishers. */
public record RealtimeTarget(String destination, UUID boardId, UUID recipientUserId) {
    private static final String BOARDS = "/topic/boards/";
    private static final String PRESENCE = "/presence";
    public static final String NOTIFICATIONS = "/user/queue/notifications";
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    /** A user queue is resolved using the verified actor or the signed relay recipient. */
    public static RealtimeTarget parse(String destination, UUID recipientUserId) {
        if (NOTIFICATIONS.equals(destination) && recipientUserId != null) {
            return new RealtimeTarget(NOTIFICATIONS, null, recipientUserId);
        }
        if (destination == null || recipientUserId != null || !destination.startsWith(BOARDS)) {
            return null;
        }
        boolean presence = destination.endsWith(PRESENCE);
        int end = destination.length() - (presence ? PRESENCE.length() : 0);
        if (end - BOARDS.length() != 36) return null;
        String id = destination.substring(BOARDS.length(), end);
        UUID board = exactUuid(id);
        return board == null ? null : new RealtimeTarget(BOARDS + board + (presence ? PRESENCE : ""), board, null);
    }

    public static UUID exactUuid(String value) {
        return value != null && UUID_TEXT.matcher(value).matches() ? UUID.fromString(value) : null;
    }

    boolean allows(String caller) {
        return switch (caller) {
            case "board" -> boardId != null;
            case "gitci" -> boardId != null && !destination.endsWith(PRESENCE);
            case "notification", "ai" -> recipientUserId != null;
            default -> false;
        };
    }
}
