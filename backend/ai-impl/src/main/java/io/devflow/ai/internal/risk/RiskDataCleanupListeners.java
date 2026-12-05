package io.devflow.ai.internal.risk;

import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Keeps deadline-risk data in step with deletions (T-037, design D6, spec "Risk data follows task and workspace
 * deletion").
 */
@Component
public class RiskDataCleanupListeners {

    private final RiskDataEraser eraser;

    public RiskDataCleanupListeners(RiskDataEraser eraser) {
        this.eraser = eraser;
    }

    /**
     * Board publishes this inside its deleting transaction and consumers must join it (as gitci does): the flags and
     * pace rows go with the task, and a Board rollback keeps them. A failure here fails the deletion, so a deleted
     * task can never be flagged later.
     */
    @EventListener
    public void on(TaskReferencesRemovedEvent event) {
        eraser.eraseTasks(event.taskIds());
    }

    /**
     * Auth publishes this inside its deleting transaction and this listener joins it (as gitci's repository cleanup
     * does): the workspace's flags and pace rows go with the workspace, an Auth rollback keeps them, and a crash
     * can never leave them behind. Board deletes the workspace's boards in its own after-commit job, which publishes
     * no {@code task.references_removed}, so this listener is what removes the workspace's rows. A scan that runs
     * before Board's job finishes can still write a flag for the workspace (Notification then drops the alert, as the
     * recipient is no longer a member); {@link RiskDataPurgeJob} deletes such a flag once its due date leaves the
     * scan window.
     */
    @EventListener
    public void on(WorkspaceDeletedEvent event) {
        eraser.eraseWorkspace(event.workspaceId());
    }
}
