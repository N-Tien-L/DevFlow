package io.devflow.auth.api;

import java.util.UUID;

/** Workspace member identity and role for assignment pickers and member management. */
public record WorkspaceMemberSummary(UUID userId, String fullName, String avatarUrl, String role) {}
