package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import io.devflow.notification.internal.NotificationPreferenceStore.MuteTarget;
import io.devflow.notification.internal.NotificationPreferenceStore.Scope;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
class NotificationEmailEligibility {
    private final AuthApi auth;
    private final BoardApi board;
    private final NotificationPreferenceStore preferences;

    NotificationEmailEligibility(AuthApi auth, BoardApi board, NotificationPreferenceStore preferences) {
        this.auth = auth;
        this.board = board;
        this.preferences = preferences;
    }

    Optional<UUID> currentBoard(Intent item) {
        var channel = preferences.channel(item.recipient(), item.category());
        if (channel.email() != item.mode()) {
            return Optional.empty();
        }
        return currentTask(item.recipient(), item.workspace(), item.task())
                .map(TaskContext::boardId)
                .filter(boardId -> !preferences.muted(item.recipient(), item.workspace(), boardId, item.task()));
    }

    Map<UUID, UUID> currentBoards(UUID user, List<Intent> items) {
        var channels = preferences.channels(user);
        var tasks = board.findTaskContexts(items.stream().map(Intent::task).collect(Collectors.toSet()));
        var targets = new HashSet<>(tasks.keySet());
        tasks.values().forEach(context -> targets.add(context.boardId()));
        items.forEach(item -> targets.add(item.workspace()));
        var mutes = preferences.matchingMutes(user, targets);
        var membership = new HashMap<UUID, Boolean>();
        var eligible = new HashMap<UUID, UUID>();
        for (Intent item : items) {
            TaskContext context = tasks.get(item.task());
            if (context == null || !context.active() || !item.workspace().equals(context.workspaceId())
                    || channels.get(item.category()).email() != item.mode()
                    || mutes.contains(new MuteTarget(item.workspace(), Scope.WORKSPACE, item.workspace()))
                    || mutes.contains(new MuteTarget(item.workspace(), Scope.BOARD, context.boardId()))
                    || mutes.contains(new MuteTarget(item.workspace(), Scope.TASK, item.task()))
                    || !membership.computeIfAbsent(item.workspace(), workspace -> auth.isWorkspaceMember(user, workspace))) {
                continue;
            }
            eligible.put(item.id(), context.boardId());
        }
        return eligible;
    }

    Optional<TaskContext> currentTask(UUID recipient, UUID workspace, UUID task) {
        if (!auth.isWorkspaceMember(recipient, workspace)) {
            return Optional.empty();
        }
        return board.findTaskContext(task)
                .filter(context -> context.active() && workspace.equals(context.workspaceId()));
    }
}
