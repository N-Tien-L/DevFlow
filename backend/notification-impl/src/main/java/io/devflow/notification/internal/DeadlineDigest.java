package io.devflow.notification.internal;

import io.devflow.board.api.OpenTaskDeadline;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.ReasonCode;
import io.devflow.notification.api.NotificationDetails;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.DeadlineDigestStore.Key;
import io.devflow.notification.internal.DeadlineDigestStore.Pending;
import io.devflow.notification.internal.DeadlineDigestStore.Waiting;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the collected deadline alert of each person, at most once a day (ai-deadline-risk-alerts). Both runners use
 * it with their own way to ask the owners.
 *
 * <p>The owners are asked before the transaction. When one of them gives no answer, the rows stay for the next run.
 */
public final class DeadlineDigest {
    /** A notification type, not a domain event. */
    public static final String TYPE = "risk.deadline_digest";
    static final LocalTime DEFAULT_TIME = LocalTime.of(9, 0);
    static final Duration RETENTION = Duration.ofDays(3);
    /** The job shares its thread with others. What is left is due again at the next run. */
    private static final Duration RUN_BUDGET = Duration.ofSeconds(30);
    private static final int TASKS_PER_READ = 100;
    private static final Logger log = LoggerFactory.getLogger(DeadlineDigest.class);

    /** What Auth and Board say now. A question without an answer throws. */
    public interface Owners {
        boolean isMember(UUID workspace, UUID user);

        /** Those of the tasks that are open in the workspace, at most 100 in one call. */
        List<OpenTaskDeadline> openTasks(UUID workspace, Set<UUID> tasks);

        /** Inside the sending transaction: false once the workspace is being erased. */
        boolean writable(UUID workspace);
    }

    /** Called after the alert has committed. */
    @FunctionalInterface
    public interface Sent {
        void announce(UUID recipient, NotificationResponse alert);
    }

    private final DeadlineDigestStore store;
    private final NotificationPreferenceStore preferences;
    private final NotificationEmailStore receipts;
    private final NotificationRepository inbox;
    private final TransactionTemplate transaction;
    private final Owners owners;
    private final Sent sent;
    private final ZoneId defaultZone;
    private final MeterRegistry metrics;

    public DeadlineDigest(JdbcTemplate jdbc, PlatformTransactionManager transactions, Owners owners, Sent sent,
            ZoneId defaultZone, MeterRegistry metrics) {
        this.store = new DeadlineDigestStore(jdbc);
        this.preferences = new NotificationPreferenceStore(jdbc);
        this.receipts = new NotificationEmailStore(jdbc);
        this.inbox = new NotificationRepository(jdbc);
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setTimeout(20);
        this.owners = owners;
        this.sent = sent;
        this.defaultZone = defaultZone;
        this.metrics = metrics;
    }

    public void run(Instant now) {
        count("expired", store.expire(now.minus(RETENTION)));
        long deadline = System.nanoTime() + RUN_BUDGET.toNanos();
        var waiting = new ArrayList<>(store.waiting());
        // People whose owner does not answer must not always be first and use up the time of the others.
        Collections.shuffle(waiting);
        for (Waiting person : waiting) {
            if (System.nanoTime() - deadline > 0) {
                return;
            }
            ZoneId zone = person.zone() == null ? defaultZone : person.zone();
            LocalTime time = person.time() == null ? DEFAULT_TIME : person.time();
            LocalDate today = LocalDate.ofInstant(now, zone);
            // What missed its day waits for the time of today, so that nobody is woken up just after midnight.
            if (DigestSchedule.nextAfter(person.oldest(), time, zone).isAfter(now)
                    || DigestSchedule.sendAt(today, time, zone).isAfter(now)) {
                continue;
            }
            try {
                send(person.recipient(), today, now);
            } catch (RuntimeException failure) {
                count("error", 1);
                log.warn("Deadline digest failed recipientId={} exceptionType={}", person.recipient(),
                        failure.getClass().getSimpleName());
            }
        }
    }

    private void send(UUID recipient, LocalDate today, Instant now) {
        // One ID for each person and day, so that the receipt keeps a second alert away.
        UUID event = UUID.nameUUIDFromBytes((TYPE + ":" + recipient + ":" + today).getBytes(StandardCharsets.UTF_8));
        if (receipts.hasReceipt(event, recipient)) {
            return;
        }
        var checked = new HashMap<Key, OpenTaskDeadline>();
        var asked = new LinkedHashSet<Key>();
        Map<UUID, List<Pending>> byWorkspace = store.pending(recipient).stream()
                .collect(Collectors.groupingBy(Pending::workspace, LinkedHashMap::new, Collectors.toList()));
        byWorkspace.forEach((workspace, rows) -> {
            rows.forEach(row -> asked.add(row.key()));
            if (owners.isMember(workspace, recipient)) {
                var tasks = openTasks(workspace, rows);
                rows.stream().filter(row -> stillTrue(row, tasks.get(row.task()), recipient))
                        .forEach(row -> checked.put(row.key(), tasks.get(row.task())));
            }
        });
        var alert = transaction.execute(status -> {
            var writable = new TreeSet<>(byWorkspace.keySet());
            writable.removeIf(workspace -> !owners.writable(workspace));
            var claimed = store.claim(recipient).stream().filter(row -> asked.contains(row.key())).toList();
            if (claimed.isEmpty()) {
                return null;
            }
            boolean inApp = preferences.channel(recipient, Category.DEADLINE_RISK).inApp();
            var kept = claimed.stream().filter(row -> inApp && writable.contains(row.workspace())
                    && checked.containsKey(row.key()) && !preferences.muted(recipient, row.workspace(),
                            checked.get(row.key()).boardId(), row.task())).toList();
            NotificationResponse stored = null;
            if (!kept.isEmpty()) {
                if (!receipts.receipt(event, recipient, now)) {
                    return null;
                }
                stored = alert(event, kept, checked, now);
                inbox.insert(recipient, stored);
            }
            claimed.forEach(row -> store.delete(recipient, row.key()));
            count("dropped", claimed.size() - kept.size());
            return stored;
        });
        if (alert != null) {
            count("sent", 1);
            sent.announce(recipient, alert);
        }
    }

    private Map<UUID, OpenTaskDeadline> openTasks(UUID workspace, List<Pending> rows) {
        var tasks = new HashMap<UUID, OpenTaskDeadline>();
        var ids = rows.stream().map(Pending::task).distinct().toList();
        for (int from = 0; from < ids.size(); from += TASKS_PER_READ) {
            owners.openTasks(workspace, Set.copyOf(ids.subList(from, Math.min(from + TASKS_PER_READ, ids.size()))))
                    .forEach(task -> tasks.put(task.taskId(), task));
        }
        return tasks;
    }

    private static boolean stillTrue(Pending row, OpenTaskDeadline task, UUID recipient) {
        return task != null && row.dueDate().equals(task.dueAt()) && (task.assigneeIds().contains(recipient)
                || !row.assigned() && task.watcherIds().contains(recipient));
    }

    /** The text is for push and for clients that do not know the details. It names no title. */
    private static NotificationResponse alert(UUID event, List<Pending> rows, Map<Key, OpenTaskDeadline> facts,
            Instant now) {
        var tasks = rows.stream().sorted(Comparator.comparing(Pending::dueDate)
                .thenComparing(row -> facts.get(row.key()).taskKey())).limit(NotificationDetails.MAX_TASKS).map(row -> {
            var task = facts.get(row.key());
            return new NotificationDetails.Task(row.task(), row.workspace(), task.taskKey(), task.title(),
                    reasonsAt(row, now));
        }).toList();
        String keys = tasks.stream().map(NotificationDetails.Task::key).collect(Collectors.joining(", "));
        int total = rows.size();
        String content = (total == 1 ? "1 of your tasks has a deadline risk: " : total
                + " of your tasks have a deadline risk: ") + keys
                + (total > tasks.size() ? " and " + (total - tasks.size()) + " more." : ".");
        var workspaces = rows.stream().map(Pending::workspace).distinct().toList();
        return new NotificationResponse(UUID.randomUUID(), event, workspaces.size() == 1 ? workspaces.getFirst() : null,
                TYPE, "Deadlines at risk", content, null, false, now, null, NotificationDetails.of(tasks, total));
    }

    /** The reasons with the time that is left now. The judged one may have been a day ago. */
    private static List<Reason> reasonsAt(Pending row, Instant now) {
        var left = Duration.between(now, row.dueDate());
        long hours = Math.min(left.abs().toHours(), Reason.MAX_HOURS);
        var codes = EnumSet.noneOf(ReasonCode.class);
        var reasons = new ArrayList<Reason>();
        for (Reason reason : row.reasons()) {
            var code = left.isNegative() && reason.code().ordinal() <= ReasonCode.SLOW_PACE.ordinal()
                    ? ReasonCode.OVERDUE : reason.code();
            if (codes.add(code)) {
                reasons.add(new Reason(code, hours));
            }
        }
        return reasons;
    }

    private void count(String result, int amount) {
        if (amount > 0) {
            metrics.counter("devflow.notification.deadline_digest", "result", result).increment(amount);
        }
    }
}
