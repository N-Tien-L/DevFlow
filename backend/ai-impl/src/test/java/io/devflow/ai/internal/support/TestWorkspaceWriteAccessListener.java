package io.devflow.ai.internal.support;

import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Stands in for Auth's Pattern C {@code workspace.write_access_requested} listener in ai-impl slice tests.
 * Grants every workspace by default so existing write tests keep working; fence tests override one workspace
 * to {@code DENIED}, {@code PENDING} (no decision) or {@code AMBIGUOUS} (duplicate decisions).
 */
@Component
public class TestWorkspaceWriteAccessListener {

    public enum Mode {
        GRANT,
        DENY,
        PENDING,
        AMBIGUOUS
    }

    private final Map<UUID, Mode> modes = new ConcurrentHashMap<>();

    @EventListener
    public void on(WorkspaceWriteAccessRequestedEvent event) {
        Mode mode = modes.getOrDefault(event.workspaceId(), Mode.GRANT);
        switch (mode) {
            case GRANT -> event.recordDecision(true);
            case DENY -> event.recordDecision(false);
            case PENDING -> {
                // Simulate a missing Auth listener: no decision is recorded.
            }
            case AMBIGUOUS -> {
                event.recordDecision(true);
                event.recordDecision(true);
            }
        }
    }

    public void deny(UUID workspaceId) {
        modes.put(workspaceId, Mode.DENY);
    }

    public void pending(UUID workspaceId) {
        modes.put(workspaceId, Mode.PENDING);
    }

    public void ambiguous(UUID workspaceId) {
        modes.put(workspaceId, Mode.AMBIGUOUS);
    }

    public void grant(UUID workspaceId) {
        modes.put(workspaceId, Mode.GRANT);
    }

    public void reset() {
        modes.clear();
    }
}
