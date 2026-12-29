package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.TaskWorkspaceCheckRequestedEvent;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TaskWorkspaceDecisionTest {
    @Test
    void recordsOneBoardDecisionForTheExactTaskAndWorkspace() {
        var tasks = mock(TaskRepository.class);
        var listener = new TaskWorkspaceDecision(tasks);
        UUID task = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        when(tasks.existsInWorkspace(task, workspace)).thenReturn(true);

        var match = new TaskWorkspaceCheckRequestedEvent(UUID.randomUUID(), workspace, task);
        listener.check(match);
        assertThat(match.responseCount()).isEqualTo(1);
        assertThat(match.decision()).isEqualTo(TaskWorkspaceCheckRequestedEvent.Decision.MATCH);

        var mismatch = new TaskWorkspaceCheckRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), task);
        listener.check(mismatch);
        assertThat(mismatch.decision()).isEqualTo(TaskWorkspaceCheckRequestedEvent.Decision.NOT_FOUND);

        listener.check(match);
        assertThat(match.decision()).isEqualTo(TaskWorkspaceCheckRequestedEvent.Decision.AMBIGUOUS);
    }
}
