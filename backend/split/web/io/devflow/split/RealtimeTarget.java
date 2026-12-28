package io.devflow.split;

import java.util.UUID;
import java.util.regex.Pattern;

/** Canonical target shared by the gateway and private relay publishers. */
public record RealtimeTarget(String destination, UUID boardId, UUID recipientUserId) {
    private static final String BOARDS = "/topic/boards/";
    private static final String PRESENCE = "/presence";
    public static final String NOTIFICATIONS = "/user/queue/notifications";
    public static final String CHAT = "/user/queue/chat";
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

    /** A user queue is resolved using the verified actor or the signed relay recipient. */
    public static RealtimeTarget parse(String destination, UUID recipientUserId) {
        if (userQueue(destination) && recipientUserId != null) {
            return new RealtimeTarget(destination, null, recipientUserId);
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

    public static RealtimeTarget board(UUID boardId) {
        return new RealtimeTarget(BOARDS + boardId, boardId, null);
    }

    public static RealtimeTarget presence(UUID boardId) {
        return new RealtimeTarget(BOARDS + boardId + PRESENCE, boardId, null);
    }

    public static RealtimeTarget chat(UUID userId) {
        return new RealtimeTarget(CHAT, null, userId);
    }

    public static boolean userQueue(String destination) {
        return NOTIFICATIONS.equals(destination) || CHAT.equals(destination);
    }

    public static UUID exactUuid(String value) {
        return value != null && UUID_TEXT.matcher(value).matches() ? UUID.fromString(value) : null;
    }

    public boolean presence() {
        return boardId != null && destination.endsWith(PRESENCE);
    }

    /** Chat frames belong to a stream that the gateway started. Every other message stands alone. */
    public boolean chat() {
        return CHAT.equals(destination);
    }

    boolean allows(String caller) {
        return switch (caller) {
            case "board" -> boardId != null;
            case "gitci" -> boardId != null && !presence();
            // The gateway reports viewers to Board. It is not a caller of its own relay.
            case "gateway" -> presence();
            case "notification" -> recipientUserId != null && !chat();
            case "ai" -> recipientUserId != null;
            default -> false;
        };
    }
}
