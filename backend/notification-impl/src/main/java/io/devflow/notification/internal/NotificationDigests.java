package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationDigestPreview;
import io.devflow.notification.api.NotificationDigestPreview.Item;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import io.devflow.notification.internal.NotificationPreferenceStore.Schedule;
import io.devflow.notification.internal.NotificationPreflight.Need;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class NotificationDigests {
    static final int DETAIL_LIMIT = 50;
    private static final Duration RETRY_DELAY = Duration.ofMinutes(5);
    private static final int PREVIEW_ATTEMPTS = 3;

    private final NotificationPreferenceStore preferences;
    private final NotificationEmailStore outbox;
    private final NotificationEmailEligibility eligibility;
    private final NotificationSettingsService settings;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate claimTransaction;
    private final NotificationPreflight preflight;

    @Autowired
    NotificationDigests(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            NotificationEmailEligibility eligibility, NotificationSettingsService settings, Clock clock,
            MeterRegistry metrics, PlatformTransactionManager manager) {
        this(preferences, outbox, eligibility, settings, clock, metrics, manager, NotificationPreflight.IN_PROCESS);
    }

    NotificationDigests(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            NotificationEmailEligibility eligibility, NotificationSettingsService settings, Clock clock,
            MeterRegistry metrics, PlatformTransactionManager manager, NotificationPreflight preflight) {
        this.preferences = preferences;
        this.outbox = outbox;
        this.eligibility = eligibility;
        this.settings = settings;
        this.clock = clock;
        this.metrics = metrics;
        this.claimTransaction = new TransactionTemplate(manager);
        this.claimTransaction.setTimeout(10);
        this.preflight = preflight;
    }

    /** {@link #preview} for a service whose owners must be asked before the read transaction. */
    NotificationDigestPreview previewWithPreflight(UUID user, TransactionTemplate readTransaction) {
        for (int attempt = 1; ; attempt++) {
            try {
                return preflight.decide(() -> previewItems(user),
                        () -> readTransaction.execute(status -> preview(user)));
            } catch (NotificationOwnerFacts.Unprepared arrived) {
                // An alert was stored between the question and the read.
                if (attempt == PREVIEW_ATTEMPTS) throw unavailable();
            } catch (NotificationOwnerAnswers.Unavailable failure) {
                throw unavailable();
            }
        }
    }

    private static NotificationException unavailable() {
        return new NotificationException(503, "Notification dependencies are unavailable.", 5L);
    }

    private Optional<Need> previewItems(UUID user) {
        var schedule = settings.schedule(user);
        return dailyItems(schedule, nextWindow(schedule, clock.instant()));
    }

    private Optional<Need> dailyItems(Schedule schedule, DigestSchedule.Window window) {
        return Optional.of(new Need(schedule.userId(), after ->
                schedule.cutoff() != null && schedule.cutoff().isBefore(window.cutoff())
                        ? outbox.dailyBatch(schedule.userId(), schedule.cutoff(), window.cutoff(), after) : List.of()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public NotificationDigestPreview preview(UUID user) {
        Instant now = clock.instant();
        var schedule = settings.schedule(user);
        var window = nextWindow(schedule, now);
        var items = new ArrayList<Item>(DETAIL_LIMIT);
        long count = 0;
        if (schedule.cutoff() != null && schedule.cutoff().isBefore(window.cutoff())) {
            Intent cursor = null;
            while (true) {
                var batch = outbox.dailyBatch(user, schedule.cutoff(), window.cutoff(), cursor);
                if (batch.isEmpty()) {
                    break;
                }
                var eligible = NotificationSettingsService.dependency(() -> eligibility.currentBoards(user, batch));
                for (Intent item : batch) {
                    if (eligible.containsKey(item.id())) {
                        count++;
                        if (items.size() < DETAIL_LIMIT) {
                            items.add(new Item(item.category(), item.occurredAt(), item.workspace(), item.task()));
                        }
                    }
                }
                cursor = batch.getLast();
            }
        }
        return new NotificationDigestPreview(schedule.zone().getId(), window.date(), window.scheduledAt(),
                count, List.copyOf(items), count > items.size());
    }

    public boolean claimDue() {
        var selected = new AtomicReference<Schedule>();
        try {
            return preflight.decide(() -> nextDue(selected),
                    () -> Boolean.TRUE.equals(claimTransaction.execute(status -> claimDue(selected))));
        } catch (RuntimeException failure) {
            Schedule schedule = selected.get();
            if (schedule == null) throw failure;
            // The failed claim rolled back. Defer just this version of the schedule without advancing its cutoff.
            var deferred = claimTransaction.execute(status -> preferences.defer(schedule, clock.instant().plus(RETRY_DELAY)));
            if (Boolean.TRUE.equals(deferred)) {
                metrics.counter("devflow.notification.email.digest.claim", "outcome", "deferred").increment();
            }
            return true;
        }
    }

    private Optional<Need> nextDue(AtomicReference<Schedule> selected) {
        Instant now = clock.instant();
        var next = preferences.nextDue(now);
        next.ifPresent(selected::set);
        return next.flatMap(schedule -> dailyItems(schedule,
                DigestSchedule.window(now, schedule.nextDue(), schedule.time(), schedule.zone())));
    }

    private boolean claimDue(AtomicReference<Schedule> selected) {
        Instant now = clock.instant();
        var due = preferences.lockNextDue(now);
        if (due.isEmpty()) {
            return false;
        }
        var schedule = due.get();
        if (!preflight.covers(schedule.userId())) {
            // Another run took the expected person. Leave this one untouched for the next call.
            return true;
        }
        selected.set(schedule);
        var window = DigestSchedule.window(now, schedule.nextDue(), schedule.time(), schedule.zone());
        Instant cutoff = schedule.cutoff();
        if (cutoff != null && cutoff.isBefore(window.cutoff())
                && !outbox.digestExists(schedule.userId(), window.date())) {
            claimItems(schedule, window, now);
            cutoff = window.cutoff();
        }
        preferences.advance(schedule.userId(), cutoff, DigestSchedule.nextAfter(now, schedule.time(), schedule.zone()));
        return true;
    }

    private DigestSchedule.Window nextWindow(Schedule schedule, Instant now) {
        Instant nextDue = schedule.nextDue() == null
                ? DigestSchedule.nextAfter(now, schedule.time(), schedule.zone()) : schedule.nextDue();
        var window = DigestSchedule.window(now, nextDue, schedule.time(), schedule.zone());
        while (outbox.digestExists(schedule.userId(), window.date())) {
            var date = window.date().plusDays(1);
            window = new DigestSchedule.Window(date, DigestSchedule.sendAt(date, schedule.time(), schedule.zone()),
                    date.atStartOfDay(schedule.zone()).toInstant());
        }
        return window;
    }

    private void claimItems(Schedule schedule, DigestSchedule.Window window, Instant now) {
        UUID run = null;
        Intent cursor = null;
        while (true) {
            var batch = outbox.dailyBatch(schedule.userId(), schedule.cutoff(), window.cutoff(), cursor);
            if (batch.isEmpty()) {
                return;
            }
            var eligible = new ArrayList<UUID>();
            var current = eligibility.currentBoards(schedule.userId(), batch);
            for (Intent item : batch) {
                if (current.containsKey(item.id())) {
                    eligible.add(item.id());
                } else {
                    outbox.cancelPending(item.id(), now);
                }
            }
            if (!eligible.isEmpty()) {
                if (run == null) {
                    run = UUID.randomUUID();
                    outbox.createDigest(run, schedule.userId(), window.date(), schedule.zone().getId(), window.cutoff(),
                            now, UUID.randomUUID());
                }
                outbox.attach(run, eligible);
            }
            cursor = batch.getLast();
        }
    }
}
