package io.devflow.notification.internal;

import io.devflow.board.api.TaskContext;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Asks Auth and Board before a transaction and answers inside it from what they said, because no transaction may wait
 * for another service. A question that was not asked before is refused instead of guessed.
 */
class NotificationOwnerFacts implements NotificationPreflight, NotificationEmailEligibility.Owners {

    /** An item appeared after the owners were asked. Asking again can succeed. */
    static final class Unprepared extends NotificationOwnerAnswers.Unavailable {
        Unprepared() {
            super("Auth and Board were not asked about this item");
        }
    }

    /** @param tasks an empty value stands for a task that is not active in its workspace */
    private record Facts(UUID user, Map<UUID, Boolean> memberships, Map<UUID, Optional<TaskContext>> tasks) {}

    private final NotificationOwnerAnswers owners;
    private final ThreadLocal<Facts> current = new ThreadLocal<>();

    NotificationOwnerFacts(NotificationOwnerAnswers owners) {
        this.owners = owners;
    }

    @Override
    public <T> T decide(Supplier<Optional<Need>> need, Supplier<T> decision) {
        var asked = need.get();
        if (asked.isEmpty()) {
            return decision.get();
        }
        current.set(ask(asked.get()));
        try {
            return decision.get();
        } finally {
            current.remove();
        }
    }

    @Override
    public boolean covers(UUID user) {
        var facts = current.get();
        return facts != null && facts.user().equals(user);
    }

    private Facts ask(Need need) {
        var wanted = new HashMap<UUID, Set<UUID>>();
        List<Intent> page = need.pages().apply(null);
        while (!page.isEmpty()) {
            page.forEach(item -> wanted.computeIfAbsent(item.workspace(), workspace -> new HashSet<>()).add(item.task()));
            page = need.pages().apply(page.getLast());
        }
        var reads = owners.withDeadline();
        var memberships = new HashMap<UUID, Boolean>();
        var tasks = new HashMap<UUID, Optional<TaskContext>>();
        wanted.forEach((workspace, ids) -> {
            memberships.put(workspace, reads.activeMembers(workspace, Set.of(need.user())).contains(need.user()));
            var boards = reads.activeTaskBoards(workspace, ids);
            ids.forEach(task -> {
                var active = Optional.ofNullable(boards.get(task))
                        .map(board -> new TaskContext(workspace, board, null, true));
                tasks.merge(task, active, (first, second) -> first.isPresent() ? first : second);
            });
        });
        return new Facts(need.user(), memberships, tasks);
    }

    @Override
    public boolean isMember(UUID user, UUID workspace) {
        var member = covers(user) ? current.get().memberships().get(workspace) : null;
        if (member == null) {
            throw new Unprepared();
        }
        return member;
    }

    @Override
    public Optional<TaskContext> task(UUID task) {
        var facts = current.get();
        var known = facts == null ? null : facts.tasks().get(task);
        if (known == null) {
            throw new Unprepared();
        }
        return known;
    }

    @Override
    public Map<UUID, TaskContext> tasks(Set<UUID> tasks) {
        var active = new HashMap<UUID, TaskContext>();
        tasks.forEach(task -> task(task).ifPresent(context -> active.put(task, context)));
        return active;
    }
}
