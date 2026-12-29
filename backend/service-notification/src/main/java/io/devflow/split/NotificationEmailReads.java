package io.devflow.split;

import io.devflow.notification.internal.NotificationOwnerAnswers;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * The signed reads behind the emails, the digests and the cleanup jobs.
 *
 * @param deadline {@link System#nanoTime()} after which no read may still run, or null for the limit of one read
 */
record NotificationEmailReads(ScopedReads reads, Long deadline) implements NotificationOwnerAnswers {
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);
    /** For all reads of one email, one digest or one page of a cleanup. */
    private static final Duration JOB_BUDGET = Duration.ofSeconds(10);

    /** A request keeps the deadline of its own decision. A job gets a new one. */
    @Override
    public NotificationOwnerAnswers withDeadline() {
        var budget = RequestContextHolder.getRequestAttributes() == null ? JOB_BUDGET
                : NotificationOwnerConfiguration.remainingBudget();
        return new NotificationEmailReads(reads, System.nanoTime() + budget.toNanos());
    }

    @Override
    public boolean workspaceExists(UUID workspace) {
        String answer = get("auth", "workspace/" + workspace);
        return usable(() -> OwnerAnswers.decision(answer));
    }

    @Override
    public Optional<String> verifiedEmail(UUID user) {
        String address = get("auth", "email/" + user);
        if (address.isEmpty()) {
            return Optional.empty();
        }
        // Something else answered. Whether an address is valid is for the sender to say: it fails the email for good,
        // and an outage would be tried again every minute for ever.
        if (address.indexOf('@') < 1) {
            throw new Unavailable("Auth gave no address");
        }
        return Optional.of(address);
    }

    @Override
    public Set<UUID> activeMembers(UUID workspace, Set<UUID> users) {
        return confirmed("auth", "members", workspace, users);
    }

    @Override
    public Map<UUID, UUID> activeTaskBoards(UUID workspace, Set<UUID> tasks) {
        return boards("active-task-contexts", workspace, tasks);
    }

    @Override
    public Optional<String> taskTitle(UUID workspace, UUID task) {
        String title = get("board", "task-title/" + workspace + "/" + task);
        return title.isEmpty() ? Optional.empty() : Optional.of(title);
    }

    @Override
    public Set<UUID> existingMembers(UUID workspace, Set<UUID> users) {
        return confirmed("auth", "known-members", workspace, users);
    }

    @Override
    public Set<UUID> existingTasks(UUID workspace, Set<UUID> tasks) {
        return boards("task-contexts", workspace, tasks).keySet();
    }

    @Override
    public Set<UUID> existingBoards(UUID workspace, Set<UUID> boards) {
        return confirmed("board", "known-boards", workspace, boards);
    }

    private Set<UUID> confirmed(String owner, String read, UUID workspace, Set<UUID> ids) {
        var confirmed = new HashSet<UUID>();
        perId(owner, read, workspace, ids).forEach((id, answer) -> {
            if (usable(() -> OwnerAnswers.decision(answer))) confirmed.add(id);
        });
        return confirmed;
    }

    private Map<UUID, UUID> boards(String read, UUID workspace, Set<UUID> tasks) {
        var boards = new HashMap<UUID, UUID>();
        perId("board", read, workspace, tasks).forEach((task, answer) -> {
            if (!"-".equals(answer)) boards.put(task, usable(() -> OwnerAnswers.uuid(answer)));
        });
        return boards;
    }

    private Map<UUID, String> perId(String owner, String read, UUID workspace, Set<UUID> ids) {
        var all = List.copyOf(ids);
        var answers = new HashMap<UUID, String>();
        for (int from = 0; from < all.size(); from += OwnerAnswers.IDS_PER_READ) {
            var asked = all.subList(from, Math.min(from + OwnerAnswers.IDS_PER_READ, all.size()));
            String answer = get(owner, read + "/" + workspace + "/" + OwnerAnswers.list(asked));
            answers.putAll(usable(() -> OwnerAnswers.perId(answer, asked)));
        }
        return answers;
    }

    private String get(String owner, String resource) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Notification owner decisions must precede local transactions");
        }
        var left = deadline == null ? READ_TIMEOUT : Duration.ofNanos(deadline - System.nanoTime());
        // An expired budget throws in ScopedReads before anything is sent.
        return usable(() -> reads.get(owner, resource, left.compareTo(READ_TIMEOUT) < 0 ? left : READ_TIMEOUT));
    }

    private static <T> T usable(java.util.function.Supplier<T> answer) {
        try {
            return answer.get();
        } catch (IllegalArgumentException | IllegalStateException failure) {
            throw new Unavailable("The owner gave no usable answer");
        }
    }
}
