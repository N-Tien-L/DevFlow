package io.devflow.split;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

final class NotificationOwnerReads {
    private NotificationOwnerReads() {}

    record Auth(ScopedReads reads, Function<UUID, List<WorkspaceSummary>> workspaces) implements AuthApi {
        @Override
        public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
            return OwnerAnswers.decision(reads.get("auth", "member/" + workspaceId + "/" + userId,
                    NotificationOwnerConfiguration.remainingBudget()));
        }

        @Override public Optional<UserSummary> findUser(UUID userId) { throw unsupported(); }
        @Override public Map<UUID, UserSummary> findUsers(Collection<UUID> userIds) { throw unsupported(); }
        @Override public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) { return workspaces.apply(userId); }
        @Override public Optional<UUID> findUserIdByGitHubId(long githubUserId) { throw unsupported(); }
        @Override public Optional<String> findVerifiedEmail(UUID userId) { throw unsupported(); }
    }

    record Board(ScopedReads reads, UUID workspace) implements BoardApi {
        @Override
        public Optional<BoardSummary> findBoard(UUID boardId) {
            // The mute endpoint needs only proof of an active board in its authorized workspace.
            return OwnerAnswers.decision(read("board", boardId.toString()))
                    ? Optional.of(new BoardSummary(boardId, workspace, null, null, false, null, null))
                    : Optional.empty();
        }

        @Override
        public Optional<TaskContext> findTaskContext(UUID taskId) {
            String result = read("task-context", taskId.toString());
            return result.isEmpty() ? Optional.empty() : Optional.of(context(result, true));
        }

        @Override
        public Map<UUID, TaskContext> findTaskContexts(Set<UUID> taskIds) {
            if (taskIds.isEmpty()) {
                return Map.of();
            }
            if (taskIds.size() > 100) {
                throw new IllegalArgumentException("At most 100 task IDs are supported");
            }
            var contexts = new HashMap<UUID, TaskContext>();
            OwnerAnswers.perId(read("task-contexts", OwnerAnswers.list(taskIds)), taskIds).forEach((task, board) -> {
                if (!"-".equals(board)) {
                    contexts.put(task, context(board, false));
                }
            });
            return Map.copyOf(contexts);
        }

        private String read(String operation, String ids) {
            return reads.get("board", operation + "/" + workspace + "/" + ids,
                    NotificationOwnerConfiguration.remainingBudget());
        }

        /** Batch reads carry board attribution only, so their tasks are never reported as active. */
        private TaskContext context(String board, boolean active) {
            return new TaskContext(workspace, UUID.fromString(board), null, active);
        }

        @Override public List<TaskSummary> findTasksByProject(UUID projectId) { throw unsupported(); }
        @Override public Optional<TaskSummary> findTask(UUID taskId) { throw unsupported(); }
        @Override public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
            throw unsupported();
        }
        @Override public List<UUID> findTaskWatcherIds(UUID taskId) { throw unsupported(); }
    }

    private static UnsupportedOperationException unsupported() {
        return new UnsupportedOperationException("Operation is outside Notification REST scope");
    }
}
