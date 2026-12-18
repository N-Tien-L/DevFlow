package io.devflow.auth.internal.listener;

import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.workspace.WorkspaceLifecycleLock;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Auth-owned synchronous Pattern C write fence (T-064): takes shared {@code 0x7064} and checks the workspace
 * exists with a plain SELECT (never locking the {@code workspaces} row, so normal Auth updates do not block
 * Board/GitCI/AI/Notification writes).
 */
@Component
public class WorkspaceWriteAccessListener {

    private final WorkspaceLifecycleLock workspaceLifecycleLock;
    private final WorkspaceRepository workspaceRepository;

    public WorkspaceWriteAccessListener(
            WorkspaceLifecycleLock workspaceLifecycleLock,
            WorkspaceRepository workspaceRepository) {
        this.workspaceLifecycleLock = workspaceLifecycleLock;
        this.workspaceRepository = workspaceRepository;
    }

    @EventListener
    public void onWorkspaceWriteAccessRequested(WorkspaceWriteAccessRequestedEvent event) {
        workspaceLifecycleLock.lockShared(event.workspaceId());
        event.recordDecision(workspaceRepository.existsById(event.workspaceId()));
    }
}
