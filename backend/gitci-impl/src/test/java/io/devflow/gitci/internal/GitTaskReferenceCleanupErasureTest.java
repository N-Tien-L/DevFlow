package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent.Participant;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** T-064 GitCI synchronous workspace erasure tests. */
class GitTaskReferenceCleanupErasureTest {

    @Test
    void erasesOnlyTargetWorkspaceRepositoriesAndAcknowledgesGitciOnce() {
        UUID workspaceA = UUID.randomUUID();
        UUID workspaceB = UUID.randomUUID();
        UUID taskA = UUID.randomUUID();
        UUID taskB = UUID.randomUUID();
        UUID foreignCommit = UUID.randomUUID();
        UUID foreignPr = UUID.randomUUID();
        BoardApi boardApi = mock(BoardApi.class);
        when(boardApi.findTasksByProject(workspaceA)).thenReturn(List.of(task(taskA, workspaceA)));
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.returnUuidsForSqlContaining("RETURNING commit_id", List.of(foreignCommit));
        jdbc.returnUuidsForSqlContaining("RETURNING pull_request_id", List.of(foreignPr));
        GitTaskReferenceCleanup cleanup = new GitTaskReferenceCleanup(jdbc, boardApi);
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspaceA, Instant.now());

        cleanup.eraseWorkspace(event);

        List<RecordingJdbcTemplate.SqlCall> repositoryDeletes = jdbc.updates.stream()
                .filter(call -> call.sql().startsWith("DELETE FROM repositories"))
                .toList();
        assertThat(repositoryDeletes).hasSize(1);
        assertThat(repositoryDeletes.getFirst().sql()).isEqualTo("DELETE FROM repositories WHERE workspace_id=?");
        assertThat(repositoryDeletes.getFirst().args()).containsExactly(workspaceA);
        assertThat(repositoryDeletes.getFirst().args()).doesNotContain(workspaceB);

        assertThat(jdbc.updates).anySatisfy(call -> {
            assertThat(call.sql()).startsWith("DELETE FROM git_domain_event_outbox WHERE task_id IN");
            assertThat(call.args()).containsExactly(taskA);
        });
        assertThat(jdbc.updates).anySatisfy(call -> {
            assertThat(call.sql()).startsWith("DELETE FROM ci_failed_task_links WHERE task_id IN");
            assertThat(call.args()).containsExactly(taskA);
        });
        assertThat(jdbc.updates).anySatisfy(call -> {
            assertThat(call.sql()).startsWith("UPDATE git_commits SET task_id=NULL WHERE task_id IN");
            assertThat(call.args()).containsExactly(taskA);
        });
        assertThat(jdbc.updates).anySatisfy(call -> {
            assertThat(call.sql()).startsWith("UPDATE pull_requests SET task_id=NULL WHERE task_id IN");
            assertThat(call.args()).containsExactly(taskA);
        });
        assertThat(jdbc.updates).noneMatch(call -> call.args().contains(taskB));

        assertThat(event.acknowledgedParticipants()).containsExactly(Participant.GITCI);
        assertThat(event.duplicatedParticipants()).isEmpty();
        assertThat(event.missingParticipants()).doesNotContain(Participant.GITCI);
        verify(boardApi).findTasksByProject(workspaceA);
        verify(boardApi, never()).findTasksByProject(workspaceB);
    }

    @Test
    void deletingWorkspaceClearsForeignSoftLinksWithoutDeletingForeignRepository() {
        UUID workspaceA = UUID.randomUUID();
        UUID workspaceB = UUID.randomUUID();
        UUID taskA = UUID.randomUUID();
        UUID taskB = UUID.randomUUID();
        UUID foreignCommit = UUID.randomUUID();
        UUID foreignPr = UUID.randomUUID();
        BoardApi boardApi = mock(BoardApi.class);
        when(boardApi.findTasksByProject(workspaceA)).thenReturn(List.of(task(taskA, workspaceA)));
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.returnUuidsForSqlContaining("RETURNING commit_id", List.of(foreignCommit));
        jdbc.returnUuidsForSqlContaining("RETURNING pull_request_id", List.of(foreignPr));
        GitTaskReferenceCleanup cleanup = new GitTaskReferenceCleanup(jdbc, boardApi);

        cleanup.eraseWorkspace(new WorkspaceErasureRequestedEvent(workspaceA, Instant.now()));

        assertThat(jdbc.updates).anySatisfy(call -> {
            assertThat(call.sql()).startsWith("UPDATE git_commits SET task_id=(SELECT CASE WHEN count(*)=1");
            assertThat(call.args()).containsExactly(foreignCommit, foreignCommit);
        });
        assertThat(jdbc.updates).anySatisfy(call -> {
            assertThat(call.sql()).startsWith("UPDATE pull_requests SET task_id=(SELECT CASE WHEN count(*)=1");
            assertThat(call.args()).containsExactly(foreignPr, foreignPr);
        });
        assertThat(jdbc.updates).noneMatch(call -> call.sql().startsWith("DELETE FROM repositories")
                && call.args().contains(workspaceB));
        assertThat(jdbc.updates).noneMatch(call -> call.args().contains(taskB));
    }

    @Test
    void repositoryDeleteFailurePropagatesWithoutAcknowledging() {
        UUID workspace = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        BoardApi boardApi = mock(BoardApi.class);
        when(boardApi.findTasksByProject(workspace)).thenReturn(List.of(task(taskId, workspace)));
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.failOnSqlStartingWith("DELETE FROM repositories");
        GitTaskReferenceCleanup cleanup = new GitTaskReferenceCleanup(jdbc, boardApi);
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspace, Instant.now());

        assertThatThrownBy(() -> cleanup.eraseWorkspace(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("simulated cleanup failure");

        assertThat(event.acknowledgedParticipants()).isEmpty();
        assertThat(event.duplicatedParticipants()).isEmpty();
        assertThat(event.missingParticipants()).contains(Participant.GITCI);
    }

    @Test
    void legacyReferenceCleanupFailurePropagatesWithoutAcknowledging() {
        UUID workspace = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        BoardApi boardApi = mock(BoardApi.class);
        when(boardApi.findTasksByProject(workspace)).thenReturn(List.of(task(taskId, workspace)));
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        jdbc.failOnSqlStartingWith("DELETE FROM git_domain_event_outbox");
        GitTaskReferenceCleanup cleanup = new GitTaskReferenceCleanup(jdbc, boardApi);
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspace, Instant.now());

        assertThatThrownBy(() -> cleanup.eraseWorkspace(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("simulated cleanup failure");

        assertThat(jdbc.updates).anyMatch(call -> call.sql().equals("DELETE FROM repositories WHERE workspace_id=?"));
        assertThat(event.acknowledgedParticipants()).isEmpty();
        assertThat(event.missingParticipants()).contains(Participant.GITCI);
    }

    @Test
    void existingWorkspaceDeletedListenerStillDeletesWorkspaceRepositories() {
        UUID workspace = UUID.randomUUID();
        UUID deletingUser = UUID.randomUUID();
        RecordingJdbcTemplate jdbc = new RecordingJdbcTemplate();
        GitTaskReferenceCleanup cleanup = new GitTaskReferenceCleanup(jdbc);

        cleanup.removeWorkspace(new WorkspaceDeletedEvent(workspace, deletingUser));

        assertThat(jdbc.updates).extracting(RecordingJdbcTemplate.SqlCall::sql).containsExactly(
                "DELETE FROM github_app_flows WHERE workspace_id=?",
                "DELETE FROM repositories WHERE workspace_id=?");
        assertThat(jdbc.updates).allSatisfy(call -> assertThat(call.args()).containsExactly(workspace));
    }

    @Test
    void eraseWorkspaceIsMandatoryTransactionalEventListenerOrderedBeforeBoardCleanup() throws Exception {
        Method method = GitTaskReferenceCleanup.class
                .getMethod("eraseWorkspace", WorkspaceErasureRequestedEvent.class);

        assertThat(method.getAnnotation(EventListener.class)).isNotNull();
        Transactional transactional = method.getAnnotation(Transactional.class);
        assertThat(transactional).isNotNull();
        assertThat(transactional.propagation()).isEqualTo(Propagation.MANDATORY);
        Order order = method.getAnnotation(Order.class);
        assertThat(order).isNotNull();
        assertThat(order.value()).isEqualTo(Ordered.HIGHEST_PRECEDENCE);
    }

    private static TaskSummary task(UUID taskId, UUID workspaceId) {
        return new TaskSummary(taskId, workspaceId, "Task", "OPEN", null, null);
    }
}
