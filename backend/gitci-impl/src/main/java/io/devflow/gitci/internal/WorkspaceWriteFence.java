package io.devflow.gitci.internal;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.Collection;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Synchronous Pattern C write fence shared by every Git/CI workspace writer (T-064).
 *
 * <p>Publishing {@code workspace.write_access_requested} makes Auth acquire the shared
 * {@code WorkspaceLifecycleLock (0x7064)} inside the caller's transaction and verify the workspace
 * still exists. Any denied, missing, duplicate or failed decision fails closed. Call this inside the
 * owning write transaction before repository row locks and before the Git/CI advisory locks
 * ({@code 13724375}, {@code 13724376}) so the shared lifecycle lock is held until commit/rollback.
 */
@Component
class WorkspaceWriteFence {
    private final ApplicationEventPublisher publisher;

    WorkspaceWriteFence(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    void require(UUID workspaceId) {
        if (workspaceId == null) {
            throw new WorkspaceWriteDeniedException();
        }
        var request = new WorkspaceWriteAccessRequestedEvent(workspaceId);
        publisher.publishEvent(request);
        if (!request.isGranted()) {
            throw new WorkspaceWriteDeniedException();
        }
    }

    /**
     * Compatibility fence for legacy constructors that predate T-064 and have no Spring publisher
     * (not selected by Spring; production always injects the component-backed fence).
     */
    static WorkspaceWriteFence legacyBackwardCompatible() {
        return new WorkspaceWriteFence(event -> {
            if (event instanceof WorkspaceWriteAccessRequestedEvent request) {
                request.recordDecision(true);
            }
        });
    }

    /** Fences multiple workspaces in deterministic unsigned 128-bit UUID lock order matching Auth. */
    void requireAll(Collection<UUID> workspaceIds) {
        if (workspaceIds == null || workspaceIds.isEmpty()) {
            return;
        }
        workspaceIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .sorted((a, b) -> {
                    int msb = Long.compareUnsigned(a.getMostSignificantBits(), b.getMostSignificantBits());
                    return msb != 0 ? msb : Long.compareUnsigned(a.getLeastSignificantBits(), b.getLeastSignificantBits());
                })
                .forEach(this::require);
    }
}
