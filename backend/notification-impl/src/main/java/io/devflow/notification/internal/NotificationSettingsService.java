package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationPreferenceStore.DEFAULT_TIME;
import static io.devflow.notification.internal.NotificationPreferenceStore.DEFAULT_ZONE;
import static io.devflow.notification.internal.NotificationPreferenceStore.HH_MM;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.notification.api.NotificationMuteEntry;
import io.devflow.notification.api.NotificationPreferences;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationPreferenceStore.MuteTarget;
import io.devflow.notification.internal.NotificationPreferenceStore.Schedule;
import io.devflow.notification.internal.NotificationPreferenceStore.Scope;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class NotificationSettingsService {
    private final NotificationPreferenceStore preferences;
    private final NotificationEmailStore outbox;
    private final AuthApi auth;
    private final Function<UUID, BoardApi> boardInWorkspace;
    private final NotificationWorkspaceWriteFence writeFence;
    private final Clock clock;

    NotificationSettingsService(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            AuthApi auth, BoardApi board, Clock clock) {
        this(preferences, outbox, auth, board, clock,
                NotificationWorkspaceWriteFence.legacyBackwardCompatible());
    }

    @org.springframework.beans.factory.annotation.Autowired
    NotificationSettingsService(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            AuthApi auth, BoardApi board, Clock clock, NotificationWorkspaceWriteFence writeFence) {
        this(preferences, outbox, auth, workspace -> board, clock, writeFence);
    }

    NotificationSettingsService(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            AuthApi auth, Function<UUID, BoardApi> boardInWorkspace, Clock clock,
            NotificationWorkspaceWriteFence writeFence) {
        this.preferences = preferences;
        this.outbox = outbox;
        this.auth = auth;
        this.boardInWorkspace = boardInWorkspace;
        this.writeFence = writeFence;
        this.clock = clock;
    }

    private static final Duration MAX_SNOOZE_DURATION = Duration.ofDays(30);

    record MuteStatus(boolean muted, boolean effectiveMuted) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public NotificationPreferences get(UUID user) {
        Schedule schedule = schedule(user);
        return new NotificationPreferences(schedule.version(), schedule.zone().getId(), HH_MM.format(schedule.time()),
                preferences.channels(user), schedule.pushEnabled(), schedule.quietHoursEnabled(),
                HH_MM.format(schedule.quietHoursStart()), HH_MM.format(schedule.quietHoursEnd()),
                schedule.criticalBypassEnabled(), schedule.snoozeUntil(), schedule.emailLanguage());
    }

    Schedule schedule(UUID user) {
        return preferences.findSchedule(user)
                .orElseGet(() -> new Schedule(user, 0, DEFAULT_ZONE, DEFAULT_TIME, null, null));
    }

    @Transactional
    public NotificationPreferences replace(UUID user, NotificationPreferences request) {
        return replace(user, request, false);
    }

    @Transactional
    public NotificationPreferences replace(UUID user, NotificationPreferences request, boolean clearSnooze) {
        if (!ZoneId.getAvailableZoneIds().contains(request.zoneId())) {
            throw new NotificationException.InvalidZone();
        }
        var zone = ZoneId.of(request.zoneId());
        var time = LocalTime.parse(request.digestTime());
        var schedule = preferences.lock(user);
        if (request.version() != schedule.version()) {
            throw new NotificationException(409, "Notification preferences have changed. Reload and try again.");
        }

        Instant now = clock.instant();
        boolean pushEnabled = request.pushEnabled() != null ? request.pushEnabled() : schedule.pushEnabled();
        boolean quietHoursEnabled = request.quietHoursEnabled() != null
                ? request.quietHoursEnabled() : schedule.quietHoursEnabled();
        LocalTime quietStart = request.quietHoursStart() != null
                ? LocalTime.parse(request.quietHoursStart()) : schedule.quietHoursStart();
        LocalTime quietEnd = request.quietHoursEnd() != null
                ? LocalTime.parse(request.quietHoursEnd()) : schedule.quietHoursEnd();
        boolean criticalBypassEnabled = request.criticalBypassEnabled() != null
                ? request.criticalBypassEnabled() : schedule.criticalBypassEnabled();
        if (quietHoursEnabled && quietStart.equals(quietEnd)) {
            throw new NotificationException(400, "Quiet hours start and end times must differ.");
        }
        Instant snoozeUntil;
        if (clearSnooze) {
            snoozeUntil = null;
        } else if (request.snoozeUntil() != null) {
            if (request.snoozeUntil().isAfter(now.plus(MAX_SNOOZE_DURATION))) {
                throw new NotificationException(400, "Snooze duration cannot exceed 30 days.");
            }
            snoozeUntil = request.snoozeUntil().isAfter(now) ? request.snoozeUntil() : null;
        } else {
            snoozeUntil = schedule.snoozeUntil();
        }

        boolean daily = request.channels().values().stream().anyMatch(channel -> channel.email() == EmailMode.DAILY);
        Instant cutoff = schedule.cutoff();
        Instant nextDue = schedule.nextDue();
        if (!daily) {
            cutoff = null;
            nextDue = null;
        } else if (nextDue == null) {
            cutoff = now;
            nextDue = DigestSchedule.nextAfter(now, time, zone);
        } else if (!schedule.zone().equals(zone) || !schedule.time().equals(time)) {
            nextDue = DigestSchedule.nextAfter(now, time, zone);
        }

        var updated = new NotificationPreferences(schedule.version() + 1, zone.getId(), HH_MM.format(time),
                request.channels(), pushEnabled, quietHoursEnabled, HH_MM.format(quietStart), HH_MM.format(quietEnd),
                criticalBypassEnabled, snoozeUntil,
                request.emailLanguage() != null ? request.emailLanguage() : schedule.emailLanguage());
        preferences.save(schedule, updated, cutoff, nextDue);
        updated.channels().forEach((category, channel) -> outbox.cancelMode(user, category, channel.email(), now));
        return updated;
    }

    @Transactional(readOnly = true)
    public List<NotificationMuteEntry> listMutes(UUID user, UUID workspaceId) {
        return preferences.listMutes(user, workspaceId);
    }

    /** Leaves out workspaces the user can no longer access, like the inbox does. */
    List<NotificationMuteEntry> listMutesWithPreflight(UUID user, UUID workspaceId, TransactionTemplate transaction) {
        var entries = transaction.execute(status -> preferences.listMutes(user, workspaceId));
        var accessible = new HashSet<UUID>();
        entries.stream().map(NotificationMuteEntry::workspaceId).distinct()
                .filter(workspace -> dependency(() -> auth.isWorkspaceMember(user, workspace)))
                .forEach(accessible::add);
        return entries.stream().filter(entry -> accessible.contains(entry.workspaceId())).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MuteStatus muteStatus(UUID user, MuteTarget target) {
        return readMuteStatus(user, target, authorize(user, target));
    }

    MuteStatus muteStatusWithPreflight(UUID user, MuteTarget target, TransactionTemplate transaction) {
        UUID boardId = authorize(user, target);
        return transaction.execute(status -> readMuteStatus(user, target, boardId));
    }

    private MuteStatus readMuteStatus(UUID user, MuteTarget target, UUID boardId) {
        boolean muted = preferences.muted(user, target);
        boolean workspaceMuted = target.scope() != Scope.WORKSPACE
                && preferences.muted(user, new MuteTarget(target.workspaceId(), Scope.WORKSPACE, target.workspaceId()));
        boolean boardMuted = target.scope() == Scope.TASK
                && preferences.muted(user, new MuteTarget(target.workspaceId(), Scope.BOARD, boardId));
        return new MuteStatus(muted, muted || workspaceMuted || boardMuted);
    }

    @Transactional(timeout = 5)
    public void mute(UUID user, MuteTarget target, boolean muted) {
        writeFence.require(target.workspaceId());
        // Check before creating the lock row, then validate the scope again under the settings lock.
        authorize(user, target);
        preferences.lock(user);
        authorize(user, target);
        applyMute(user, target, muted, page -> affectedByBoardMute(target, page));
    }

    /** The split owner checks remote state before acquiring the local settings lock. */
    void muteWithPreflight(UUID user, MuteTarget target, boolean muted, TransactionTemplate transaction,
                           BiFunction<UUID, UUID, Instant> checkWriteAccess) {
        boolean boardMute = muted && target.scope() == Scope.BOARD;
        for (int attempt = 0; attempt < 2; attempt++) {
            authorize(user, target);
            var pending = new ArrayList<UUID>();
            var affected = new HashSet<UUID>();
            if (boardMute) {
                visitPendingTasks(user, target.workspaceId(), page -> {
                    pending.addAll(page);
                    affected.addAll(affectedByBoardMute(target, page));
                });
            }
            Instant expiresAt = checkWriteAccess.apply(user, target.workspaceId());
            if (expiresAt == null) {
                throw new NotificationWorkspaceWriteDeniedException();
            }
            boolean committed = Boolean.TRUE.equals(transaction.execute(status -> {
                requireFreshWriteDecision(expiresAt);
                preferences.lock(user);
                if (boardMute) {
                    var current = new ArrayList<UUID>();
                    visitPendingTasks(user, target.workspaceId(), current::addAll);
                    if (!current.equals(pending)) {
                        status.setRollbackOnly();
                        return false;
                    }
                }
                requireFreshWriteDecision(expiresAt);
                applyMute(user, target, muted, page -> page.stream().filter(affected::contains).toList());
                requireFreshWriteDecision(expiresAt);
                return true;
            }));
            if (committed) {
                return;
            }
        }
        throw new NotificationException(409, "NOTIFICATION_MUTE_CONFLICT",
                "Notification mute targets changed. Retry the request.");
    }

    private static void requireFreshWriteDecision(Instant expiresAt) {
        if (!Instant.now().isBefore(expiresAt)) {
            throw new NotificationException(503, "Notification dependencies are unavailable.", 5L);
        }
    }

    private void applyMute(UUID user, MuteTarget target, boolean muted, Function<List<UUID>, List<UUID>> affected) {
        Instant now = clock.instant();
        preferences.setMuted(user, target, muted, now);
        if (!muted) {
            return;
        }
        if (target.scope() == Scope.TASK) {
            outbox.cancelTask(user, target.workspaceId(), target.targetId(), now);
            return;
        }
        visitPendingTasks(user, target.workspaceId(), page -> outbox.cancelTasks(user, target.workspaceId(),
                target.scope() == Scope.WORKSPACE ? page : affected.apply(page), now));
    }

    private void visitPendingTasks(UUID user, UUID workspace, java.util.function.Consumer<List<UUID>> visit) {
        UUID cursor = null;
        while (true) {
            var page = outbox.pendingTasks(user, workspace, cursor);
            if (page.isEmpty()) return;
            visit.accept(page);
            cursor = page.getLast();
        }
    }

    private List<UUID> affectedByBoardMute(MuteTarget target, List<UUID> page) {
        var contexts = dependency(() -> boardInWorkspace.apply(target.workspaceId()).findTaskContexts(Set.copyOf(page)));
        return page.stream().filter(task -> {
            var context = contexts.get(task);
            return context == null || !target.workspaceId().equals(context.workspaceId())
                    || target.targetId().equals(context.boardId());
        }).toList();
    }

    private UUID authorize(UUID user, MuteTarget target) {
        if (target.scope() == Scope.WORKSPACE && !target.workspaceId().equals(target.targetId())) {
            throw new NotificationException(400, "For WORKSPACE scope, targetId must equal workspaceId.");
        }
        if (!dependency(() -> auth.isWorkspaceMember(user, target.workspaceId()))) {
            throw notFound();
        }
        if (target.scope() == Scope.WORKSPACE) {
            return null;
        }
        BoardApi board = boardInWorkspace.apply(target.workspaceId());
        if (target.scope() == Scope.BOARD) {
            return dependency(() -> board.findBoard(target.targetId()))
                    .filter(summary -> target.workspaceId().equals(summary.workspaceId()) && !summary.archived())
                    .map(summary -> summary.id()).orElseThrow(NotificationSettingsService::notFound);
        }
        return dependency(() -> board.findTaskContext(target.targetId()))
                .filter(context -> context.active() && target.workspaceId().equals(context.workspaceId()))
                .map(TaskContext::boardId).orElseThrow(NotificationSettingsService::notFound);
    }

    static <T> T dependency(java.util.function.Supplier<T> lookup) {
        try {
            return lookup.get();
        } catch (NotificationOwnerFacts.Unprepared retry) {
            throw retry;
        } catch (RuntimeException exception) {
            throw new NotificationException(503, "Notification dependencies are unavailable.", 5L);
        }
    }

    private static NotificationException notFound() {
        return new NotificationException(404, "Notification scope not found.");
    }
}
