package io.devflow.board.api;

import java.util.UUID;

/** Validated mention stored with a task comment; offsets index the sanitized comment content in UTF-16 units. */
public record TaskCommentMention(UUID userId, int start, int end) {}
