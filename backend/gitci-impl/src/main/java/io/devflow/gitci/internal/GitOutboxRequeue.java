package io.devflow.gitci.internal;

import java.util.List;
import java.util.UUID;

/** Puts FAILED Git events back in the queue. Runs inside the caller's transaction. */
interface GitOutboxRequeue {
    boolean requeueInWorkspace(UUID workspaceId, UUID eventId);

    List<UUID> requeueFilteredInWorkspace(UUID workspaceId, UUID repositoryId, String eventType, int limit);
}
