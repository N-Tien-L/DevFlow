package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationPreferenceStore.timestamp;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.common.event.WorkspaceDeletedEvent;
import io.devflow.notification.internal.NotificationPreferenceStore.Scope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class NotificationEmailCleanup {
    private static final Logger log = LoggerFactory.getLogger(NotificationEmailCleanup.class);
    private static final int PAGE_SIZE = 200;
    private static final UUID FIRST_ID = new UUID(0, 0);

    private final JdbcTemplate jdbc;
    private final Existing existing;
    private final Clock clock;
    private final NotificationProperties properties;

    private UUID emailCursor = FIRST_ID;
    private MuteRow muteCursor;

    enum Kind { TASK, BOARD, MEMBER }

    /** @param id a user for {@link Kind#MEMBER} */
    record Target(Kind kind, UUID workspace, UUID id) {}

    /**
     * Finds the targets that still exist, archived ones included. Everything else is removed, so an implementation
     * must throw unless each target has an answer from its owner.
     */
    @FunctionalInterface
    interface Existing {
        Set<Target> of(Set<Target> targets);

        /** Asks the owners in batches, under one deadline for the whole page. */
        static Existing askedFrom(NotificationOwnerAnswers owners) {
            return targets -> {
                var reads = owners.withDeadline();
                var wanted = new LinkedHashMap<Kind, Map<UUID, Set<UUID>>>();
                targets.forEach(target -> wanted.computeIfAbsent(target.kind(), kind -> new LinkedHashMap<>())
                        .computeIfAbsent(target.workspace(), workspace -> new LinkedHashSet<>()).add(target.id()));
                var found = new HashSet<Target>();
                wanted.forEach((kind, workspaces) -> workspaces.forEach((workspace, ids) -> {
                    var present = switch (kind) {
                        case TASK -> reads.existingTasks(workspace, ids);
                        case BOARD -> reads.existingBoards(workspace, ids);
                        case MEMBER -> reads.existingMembers(workspace, ids);
                    };
                    present.forEach(id -> found.add(new Target(kind, workspace, id)));
                }));
                return found;
            };
        }
    }

    @Autowired
    NotificationEmailCleanup(JdbcTemplate jdbc, AuthApi auth, BoardApi board, Clock clock,
            NotificationProperties properties) {
        this(jdbc, targets -> targets.stream().filter(target -> switch (target.kind()) {
            case TASK -> board.findTaskContext(target.id())
                    .filter(context -> target.workspace().equals(context.workspaceId())).isPresent();
            case BOARD -> board.findBoard(target.id())
                    .filter(context -> target.workspace().equals(context.workspaceId())).isPresent();
            case MEMBER -> auth.isWorkspaceMember(target.id(), target.workspace());
        }).collect(Collectors.toSet()), clock, properties);
    }

    NotificationEmailCleanup(JdbcTemplate jdbc, Existing existing, Clock clock, NotificationProperties properties) {
        this.jdbc = jdbc;
        this.existing = existing;
        this.clock = clock;
        this.properties = properties;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void removeWorkspace(WorkspaceDeletedEvent event) {
        removeWorkspaceRows(event.workspaceId());
    }

    void removeWorkspaceRows(UUID workspace) {
        jdbc.update("DELETE FROM notification_mutes WHERE workspace_id = ?", workspace);
        jdbc.update("DELETE FROM notification_email_outbox WHERE workspace_id = ?", workspace);
    }

    @Scheduled(cron = "${devflow.notification.email.retention-cron:0 30 3 * * *}", zone = "UTC")
    public void retain() {
        Instant now = clock.instant();
        var terminal = timestamp(now.minus(Duration.ofDays(30)));
        var receipts = timestamp(now.minus(Duration.ofDays(90)));
        int size = properties.getCleanupBatchSize();
        try {
            for (int batch = 0; batch < properties.getCleanupMaxBatches(); batch++) {
                int jobs = jdbc.update("""
                        DELETE FROM notification_email_outbox WHERE id IN (
                            SELECT id FROM notification_email_outbox
                            WHERE status IN ('SENT','FAILED','CANCELLED') AND next_attempt_at < ?
                            ORDER BY next_attempt_at, id LIMIT ?)
                        """, terminal, size);
                int runs = jdbc.update("""
                        DELETE FROM notification_digest_runs WHERE id IN (
                            SELECT run.id FROM notification_digest_runs run
                            WHERE run.status IN ('SENT','FAILED','CANCELLED') AND run.next_attempt_at < ?
                                AND NOT EXISTS (SELECT 1 FROM notification_email_outbox item
                                                WHERE item.digest_run_id = run.id)
                            ORDER BY run.next_attempt_at, run.id LIMIT ?)
                        """, terminal, size);
                int events = jdbc.update("""
                        DELETE FROM notification_receipts WHERE (event_id, recipient_id) IN (
                            SELECT receipt.event_id, receipt.recipient_id FROM notification_receipts receipt
                            WHERE receipt.received_at < ?
                                AND NOT EXISTS (SELECT 1 FROM notifications inbox
                                    WHERE inbox.event_id = receipt.event_id AND inbox.recipient_id = receipt.recipient_id)
                                AND NOT EXISTS (SELECT 1 FROM notification_email_outbox item
                                    WHERE item.event_id = receipt.event_id AND item.recipient_id = receipt.recipient_id)
                            ORDER BY receipt.received_at, receipt.event_id, receipt.recipient_id LIMIT ?)
                        """, receipts, size);
                if (jobs < size && runs < size && events < size) {
                    break;
                }
            }
        } catch (RuntimeException exception) {
            log.warn("Notification email retention failed");
        }
    }

    @Scheduled(cron = "${devflow.notification.email.orphan-cleanup-cron:0 */5 * * * *}", zone = "UTC")
    public void removeOrphans() {
        try {
            removeOrphanWork();
            removeOrphanMutes();
        } catch (RuntimeException exception) {
            log.warn("Notification email orphan cleanup failed");
        }
    }

    private void removeOrphanWork() {
        var items = jdbc.query("""
                SELECT id, workspace_id, task_id FROM notification_email_outbox
                WHERE id > ? AND status IN ('PENDING', 'PROCESSING') ORDER BY id LIMIT ?
                """, (row, index) -> new WorkRow(row.getObject("id", UUID.class),
                row.getObject("workspace_id", UUID.class), row.getObject("task_id", UUID.class)),
                emailCursor, PAGE_SIZE);
        var present = existing.of(items.stream().map(WorkRow::target).collect(Collectors.toSet()));
        for (WorkRow item : items) {
            if (!present.contains(item.target())) {
                jdbc.update("DELETE FROM notification_email_outbox WHERE id = ?", item.id());
            }
        }
        emailCursor = items.size() < PAGE_SIZE ? FIRST_ID : items.getLast().id();
    }

    private void removeOrphanMutes() {
        String cursor = muteCursor == null ? "" : "WHERE (user_id, workspace_id, scope, target_id) > (?, ?, ?, ?)";
        Object[] arguments = muteCursor == null ? new Object[]{PAGE_SIZE}
                : new Object[]{muteCursor.user(), muteCursor.workspace(), muteCursor.scope(), muteCursor.target(), PAGE_SIZE};
        List<MuteRow> mutes = jdbc.query("""
                SELECT user_id, workspace_id, scope, target_id, created_at FROM notification_mutes
                %s ORDER BY user_id, workspace_id, scope, target_id LIMIT ?
                """.formatted(cursor), (row, index) -> new MuteRow(row.getObject("user_id", UUID.class),
                row.getObject("workspace_id", UUID.class), row.getString("scope"),
                row.getObject("target_id", UUID.class), row.getObject("created_at", OffsetDateTime.class)),
                arguments);
        var present = existing.of(mutes.stream().map(MuteRow::existence).collect(Collectors.toSet()));
        for (MuteRow mute : mutes) {
            if (!present.contains(mute.existence())) {
                jdbc.update("""
                        DELETE FROM notification_mutes WHERE user_id = ? AND workspace_id = ? AND scope = ?
                            AND target_id = ? AND created_at = ?
                        """, mute.user(), mute.workspace(), mute.scope(), mute.target(), mute.createdAt());
            }
        }
        muteCursor = mutes.size() < PAGE_SIZE ? null : mutes.getLast();
    }

    private record WorkRow(UUID id, UUID workspace, UUID task) {
        Target target() {
            return new Target(Kind.TASK, workspace, task);
        }
    }

    private record MuteRow(UUID user, UUID workspace, String scope, UUID target, OffsetDateTime createdAt) {
        /** What the mute depends on. The settings API stores a workspace mute only with its workspace as the target. */
        Target existence() {
            return switch (Scope.valueOf(scope)) {
                case TASK -> new Target(Kind.TASK, workspace, target);
                case BOARD -> new Target(Kind.BOARD, workspace, target);
                case WORKSPACE -> new Target(Kind.MEMBER, workspace, user);
            };
        }
    }
}
