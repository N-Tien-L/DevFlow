package io.devflow.board.internal;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Pattern C synchronous workspace write fence for Board writers (T-064).
 *
 * <p>Publishes {@link WorkspaceWriteAccessRequestedEvent} so Auth acquires the shared {@code 0x7064}
 * lifecycle advisory lock (Level 2 in the global lock hierarchy) and confirms the workspace still exists
 * before Board takes {@link UserWriteLock} (Level 4), {@link WorkspaceAttachmentLock} (Level 5), or
 * {@code boards} row locks (Level 6). Fails closed on missing, duplicate, or throwing listeners.
 */
@Component
public class BoardWorkspaceWriteFence {

    private static final Logger log = LoggerFactory.getLogger(BoardWorkspaceWriteFence.class);

    private final ApplicationEventPublisher eventPublisher;

    public BoardWorkspaceWriteFence(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
    }

    /**
     * Acquires the shared workspace lifecycle lock for the current transaction and reports whether
     * writes to {@code workspaceId} are allowed.
     *
     * @return {@code true} if Auth granted write access, {@code false} if Auth denied it (deleted/missing)
     * @throws BoardApiException (503) if no listener responded, multiple listeners responded, or the check failed
     */
    public boolean isAllowed(UUID workspaceId) {
        if (workspaceId == null) {
            return false;
        }
        WorkspaceWriteAccessRequestedEvent event = new WorkspaceWriteAccessRequestedEvent(workspaceId);
        try {
            eventPublisher.publishEvent(event);
        } catch (RuntimeException ex) {
            log.error("Workspace write-access fence failed for workspaceId={}: {}",
                    workspaceId, ex.getClass().getSimpleName());
            throw BoardApiException.unavailable();
        }
        if (event.responseCount() != 1) {
            log.error("Workspace write-access fence returned {} decisions for workspaceId={}",
                    event.responseCount(), workspaceId);
            throw BoardApiException.unavailable();
        }
        return switch (event.decision()) {
            case GRANTED -> true;
            case DENIED -> false;
            case PENDING, AMBIGUOUS -> {
                log.error("Workspace write-access fence returned {} for workspaceId={}",
                        event.decision(), workspaceId);
                throw BoardApiException.unavailable();
            }
        };
    }
}
