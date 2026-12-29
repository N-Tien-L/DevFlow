package io.devflow.ai.internal;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Synchronous Pattern C write fence shared by every AI workspace writer (T-064).
 *
 * <p>Publishing {@code workspace.write_access_requested} makes Auth acquire the shared
 * {@code WorkspaceLifecycleLock (0x7064)} inside the caller's transaction and verify the workspace still
 * exists. Any denied, missing, duplicate or failed decision fails closed. Call this inside the owning
 * write transaction before persisting any workspace-scoped AI row so the shared lifecycle lock is held
 * until commit or rollback.
 */
@Component
public class AiWorkspaceWriteFence {

    private final ApplicationEventPublisher publisher;

    public AiWorkspaceWriteFence(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    public void require(UUID workspaceId) {
        if (workspaceId == null) {
            throw new AiWorkspaceWriteDeniedException();
        }
        WorkspaceWriteAccessRequestedEvent request = new WorkspaceWriteAccessRequestedEvent(workspaceId);
        publisher.publishEvent(request);
        if (!request.isGranted()) {
            throw new AiWorkspaceWriteDeniedException();
        }
    }

    /** Fences multiple workspaces in deterministic unsigned 128-bit UUID lock order matching Auth. */
    public void requireAll(Collection<UUID> workspaceIds) {
        if (workspaceIds == null || workspaceIds.isEmpty()) {
            return;
        }
        workspaceIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted((left, right) -> {
                    int msb = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
                    return msb != 0
                            ? msb
                            : Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
                })
                .forEach(this::require);
    }
}
