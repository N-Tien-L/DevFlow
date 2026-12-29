package io.devflow.board.internal;

import java.util.UUID;

/** Parses strict canonical Board STOMP topic destinations for mutations and realtime presence. */
record BoardTopicDestination(UUID boardId, boolean presence) {

    static final String BOARD_TOPIC_PREFIX = "/topic/boards/";
    static final String PRESENCE_SUFFIX = "/presence";

    static boolean isBoardTopic(String destination) {
        return destination != null && destination.startsWith(BOARD_TOPIC_PREFIX);
    }

    static BoardTopicDestination parse(String destination) {
        if (!isBoardTopic(destination)) {
            return null;
        }
        String suffix = destination.substring(BOARD_TOPIC_PREFIX.length());
        boolean presence = false;
        String idPart = suffix;
        if (suffix.endsWith(PRESENCE_SUFFIX)) {
            presence = true;
            idPart = suffix.substring(0, suffix.length() - PRESENCE_SUFFIX.length());
        }
        if (idPart.isEmpty()) {
            return null;
        }
        try {
            UUID boardId = UUID.fromString(idPart);
            if (!boardId.toString().equals(idPart)) {
                return null;
            }
            return new BoardTopicDestination(boardId, presence);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static String presenceTopic(UUID boardId) {
        return BOARD_TOPIC_PREFIX + boardId + PRESENCE_SUFFIX;
    }
}
