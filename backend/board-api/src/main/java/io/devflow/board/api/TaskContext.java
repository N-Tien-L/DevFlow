package io.devflow.board.api;

import java.util.UUID;

/** Minimal current scope for delivery checks. */
public record TaskContext(UUID workspaceId, UUID boardId, UUID assigneeId, boolean active) {}
