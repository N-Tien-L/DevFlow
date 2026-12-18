package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationPreferenceStore.DEFAULT_TIME;
import static io.devflow.notification.internal.NotificationPreferenceStore.DEFAULT_ZONE;

import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.notification.api.NotificationPreferences;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationPreferenceStore.MuteTarget;
import io.devflow.notification.internal.NotificationPreferenceStore.Schedule;
import io.devflow.notification.internal.NotificationPreferenceStore.Scope;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class NotificationSettingsService {
    private final NotificationPreferenceStore preferences;
    private final NotificationEmailStore outbox;
    private final AuthApi auth;
    private final BoardApi board;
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
        this.preferences = preferences;
        this.outbox = outbox;
        this.auth = auth;
        this.board = board;
        this.writeFence = writeFence;
        this.clock = clock;
    }

    record MuteStatus(boolean muted, boolean effectiveMuted) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public NotificationPreferences get(UUID user) {
        Schedule schedule = schedule(user);
        return new NotificationPreferences(schedule.version(), schedule.zone().getId(), schedule.time().toString(),
                preferences.channels(user));
    }

    Schedule schedule(UUID user) {
        return preferences.findSchedule(user)
                .orElseGet(() -> new Schedule(user, 0, DEFAULT_ZONE, DEFAULT_TIME, null, null));
    }

    @Transactional
    public NotificationPreferences replace(UUID user, NotificationPreferences request) {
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

        var updated = new NotificationPreferences(schedule.version() + 1, zone.getId(), time.toString(), request.channels());
        preferences.save(schedule, updated, cutoff, nextDue);
        updated.channels().forEach((category, channel) -> outbox.cancelMode(user, category, channel.email(), now));
        return updated;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public MuteStatus muteStatus(UUID user, MuteTarget target) {
        UUID boardId = authorize(user, target);
        boolean muted = preferences.muted(user, target);
        boolean inherited = target.scope() == Scope.TASK
                && preferences.muted(user, new MuteTarget(target.workspaceId(), Scope.BOARD, boardId));
        return new MuteStatus(muted, muted || inherited);
    }

    @Transactional(timeout = 5)
    public void mute(UUID user, MuteTarget target, boolean muted) {
        writeFence.require(target.workspaceId());
        // Check before creating the lock row, then validate the scope again under the settings lock.
        authorize(user, target);
        preferences.lock(user);
        authorize(user, target);
        Instant now = clock.instant();
        preferences.setMuted(user, target, muted, now);
        if (!muted) {
            return;
        }
        if (target.scope() == Scope.TASK) {
            outbox.cancelTask(user, target.workspaceId(), target.targetId(), now);
            return;
        }
        UUID cursor = null;
        while (true) {
            var page = outbox.pendingTasks(user, target.workspaceId(), cursor);
            if (page.isEmpty()) return;
            var contexts = dependency(() -> board.findTaskContexts(Set.copyOf(page)));
            var affected = page.stream().filter(task -> {
                var context = contexts.get(task);
                return context == null || !target.workspaceId().equals(context.workspaceId())
                        || target.targetId().equals(context.boardId());
            }).toList();
            outbox.cancelTasks(user, target.workspaceId(), affected, now);
            cursor = page.getLast();
        }
    }

    private UUID authorize(UUID user, MuteTarget target) {
        if (!dependency(() -> auth.isWorkspaceMember(user, target.workspaceId()))) {
            throw notFound();
        }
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
        } catch (RuntimeException exception) {
            throw new NotificationException(503, "Notification dependencies are unavailable.", 5L);
        }
    }

    private static NotificationException notFound() {
        return new NotificationException(404, "Notification scope not found.");
    }
}
