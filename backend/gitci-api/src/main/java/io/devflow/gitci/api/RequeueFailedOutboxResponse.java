package io.devflow.gitci.api;

import java.util.List;
import java.util.UUID;

/** Result of an audited admin/ops FAILED outbox requeue operation. */
public record RequeueFailedOutboxResponse(
        int requeuedCount,
        List<UUID> requeuedIds) {
}
