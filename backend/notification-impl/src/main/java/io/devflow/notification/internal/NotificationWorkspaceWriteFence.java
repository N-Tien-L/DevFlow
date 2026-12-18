package io.devflow.notification.internal;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Synchronous Pattern C write fence shared by every workspace-scoped Notification writer (T-064).
 *
 * <p>Publishing {@code workspace.write_access_requested} makes Auth acquire the shared
 * {@code WorkspaceLifecycleLock (0x7064)} inside the caller's transaction and verify the workspace still
 * exists. Any denied, missing, duplicate or failed decision fails closed. Call this before persisting any
 * workspace-scoped Notification row so the shared lifecycle lock is held until commit or rollback.
 */
@Component
class NotificationWorkspaceWriteFence {

    private final ApplicationEventPublisher publisher;

    NotificationWorkspaceWriteFence(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    void require(UUID workspaceId) {
        if (workspaceId == null) {
            throw new NotificationWorkspaceWriteDeniedException();
        }
        var request = new WorkspaceWriteAccessRequestedEvent(workspaceId);
        publisher.publishEvent(request);
        if (!request.isGranted()) {
            throw new NotificationWorkspaceWriteDeniedException();
        }
    }

    /**
     * Compatibility fence for legacy unit-test constructors that predate T-064 and have no Spring
     * publisher. Production always injects the component-backed fence via the {@code @Autowired}
     * constructor.
     */
    static NotificationWorkspaceWriteFence legacyBackwardCompatible() {
        return new NotificationWorkspaceWriteFence(event -> {
            if (event instanceof WorkspaceWriteAccessRequestedEvent request) {
                request.recordDecision(true);
            }
        });
    }
}
