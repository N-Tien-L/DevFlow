package io.devflow.board.internal;

import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.TaskWorkspaceCheckRequestedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class TaskWorkspaceDecision {
    private final TaskRepository tasks;

    TaskWorkspaceDecision(TaskRepository tasks) {
        this.tasks = tasks;
    }

    @EventListener
    public void check(TaskWorkspaceCheckRequestedEvent event) {
        // Workspace members can still read archived tasks in the modal.
        event.recordDecision(tasks.existsInWorkspace(event.taskId(), event.workspaceId()));
    }
}
