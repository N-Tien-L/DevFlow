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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class NotificationEmailEligibility {
    /** The questions about other modules. An answer that cannot be given throws. */
    interface Owners {
        boolean isMember(UUID user, UUID workspace);

        Optional<TaskContext> task(UUID task);

        Map<UUID, TaskContext> tasks(Set<UUID> tasks);
    }

    private final Owners owners;
    private final NotificationPreferenceStore preferences;

    @Autowired
    NotificationEmailEligibility(AuthApi auth, BoardApi board, NotificationPreferenceStore preferences) {
        this(new Owners() {
            @Override
            public boolean isMember(UUID user, UUID workspace) {
                return auth.isWorkspaceMember(user, workspace);
            }

            @Override
            public Optional<TaskContext> task(UUID task) {
                return board.findTaskContext(task);
            }

            @Override
            public Map<UUID, TaskContext> tasks(Set<UUID> tasks) {
                return board.findTaskContexts(tasks);
            }
        }, preferences);
    }

    NotificationEmailEligibility(Owners owners, NotificationPreferenceStore preferences) {
        this.owners = owners;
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
        var tasks = owners.tasks(items.stream().map(Intent::task).collect(Collectors.toSet()));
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
                    || !membership.computeIfAbsent(item.workspace(), workspace -> owners.isMember(user, workspace))) {
                continue;
            }
            eligible.put(item.id(), context.boardId());
        }
        return eligible;
    }

    Optional<TaskContext> currentTask(UUID recipient, UUID workspace, UUID task) {
        if (!owners.isMember(recipient, workspace)) {
            return Optional.empty();
        }
        return owners.task(task)
                .filter(context -> context.active() && workspace.equals(context.workspaceId()));
    }
}
