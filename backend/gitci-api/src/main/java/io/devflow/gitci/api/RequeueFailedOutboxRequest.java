package io.devflow.gitci.api;

import java.util.UUID;

/** Optional filter criteria for bulk requeueing FAILED Git outbox rows in a workspace. */
public record RequeueFailedOutboxRequest(
        UUID repositoryId,
        String eventType,
        Integer limit) {
}
