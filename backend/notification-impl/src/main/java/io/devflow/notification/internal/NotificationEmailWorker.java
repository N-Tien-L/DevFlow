package io.devflow.notification.internal;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.internal.NotificationEmailSender.Delivery;
import io.devflow.notification.internal.NotificationEmailSender.Detail;
import io.devflow.notification.internal.NotificationEmailSender.Handoff;
import io.devflow.notification.internal.NotificationEmailStore.Claim;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import io.devflow.notification.internal.NotificationEmailStore.Queue;
import io.devflow.notification.internal.NotificationEmailStore.Status;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class NotificationEmailWorker {
    private static final Logger log = LoggerFactory.getLogger(NotificationEmailWorker.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    /** The wait when an attempt could not reach the mail server's decision, so it does not count. */
    private static final Duration UNCOUNTED_DELAY = Duration.ofMinutes(1);

    /** No further title is asked for after this time. An email without titles is better than a late one. */
    private static final Duration TITLE_BUDGET = Duration.ofSeconds(2);

    private static final class StaleClaim extends RuntimeException {}

    private final NotificationPreferenceStore preferences;
    private final NotificationEmailStore outbox;
    private final NotificationEmailEligibility eligibility;
    private final NotificationEmailSender sender;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;
    private final NotificationPreflight preflight;
    private final BiFunction<UUID, UUID, Optional<String>> titles;

    @Autowired
    NotificationEmailWorker(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            NotificationEmailEligibility eligibility, NotificationEmailSender sender, Clock clock,
            MeterRegistry metrics, PlatformTransactionManager manager, BoardApi board) {
        this(preferences, outbox, eligibility, sender, clock, metrics, manager, NotificationPreflight.IN_PROCESS,
                (workspace, task) -> board.findTask(task).filter(found -> workspace.equals(found.projectId()))
                        .map(TaskSummary::title));
    }

    NotificationEmailWorker(NotificationPreferenceStore preferences, NotificationEmailStore outbox,
            NotificationEmailEligibility eligibility, NotificationEmailSender sender, Clock clock,
            MeterRegistry metrics, PlatformTransactionManager manager, NotificationPreflight preflight,
            BiFunction<UUID, UUID, Optional<String>> titles) {
        this.preferences = preferences;
        this.outbox = outbox;
        this.eligibility = eligibility;
        this.sender = sender;
        this.clock = clock;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setTimeout(10);
        this.preflight = preflight;
        this.titles = titles;
    }

    boolean process(Queue queue) {
        long started = System.nanoTime();
        Instant now = clock.instant();
        var claim = transaction.execute(status -> outbox.claim(queue, now, now.plus(LEASE)));
        if (claim == null || claim.isEmpty()) {
            return false;
        }
        Claim job = claim.get();
        var previous = MDC.getCopyOfContextMap();
        MDC.clear();
        MDC.put("correlationId", job.correlation().toString());
        try {
            if (job.attempts() > NotificationEmailStore.MAX_ATTEMPTS) {
                record(job, Status.FAILED, null, now, started);
            } else {
                dispatch(job);
            }
        } finally {
            MDC.clear();
            if (previous != null) {
                MDC.setContextMap(previous);
            }
        }
        return true;
    }

    private void dispatch(Claim job) {
        long started = System.nanoTime();
        Status result;
        // Why an attempt does not count, or null when it does.
        String uncounted = null;
        try {
            result = sender.send(job.recipient(), job.id(), () -> handoff(job)) ? Status.SENT : Status.CANCELLED;
        } catch (StaleClaim exception) {
            return;
        } catch (NotificationEmailSender.PermanentFailure exception) {
            result = Status.FAILED;
        } catch (CallNotPermittedException exception) {
            result = Status.PENDING;
            uncounted = "breaker_open";
        } catch (NotificationOwnerAnswers.Unavailable exception) {
            // An outage of Auth or Board says nothing about this email.
            result = Status.PENDING;
            uncounted = "owner_unavailable";
        } catch (RuntimeException exception) {
            result = job.attempts() >= NotificationEmailStore.MAX_ATTEMPTS ? Status.FAILED : Status.PENDING;
        }

        Instant now = clock.instant();
        Duration delay = uncounted != null ? UNCOUNTED_DELAY : retryDelay(job.attempts());
        Instant next = result == Status.PENDING ? now.plus(delay) : now;
        Status outcome = result;
        boolean refundAttempt = uncounted != null;
        boolean updated = Boolean.TRUE.equals(transaction.execute(
                status -> outbox.finish(job, outcome, next, now, refundAttempt)));
        if (updated) {
            record(job, outcome, uncounted, now, started);
        }
    }

    private Handoff handoff(Claim job) {
        // Read before the decision, which still drops every task the recipient may no longer see.
        var known = titles(job);
        Delivery delivery = preflight.decide(
                () -> Optional.of(new NotificationPreflight.Need(job.recipient(), after -> items(job, after))),
                () -> transaction.execute(status -> selectEligibleWork(job, known)));
        long expiresNanos = System.nanoTime() + NotificationSmtpTransport.HANDOFF_BUDGET.toNanos();
        if (delivery == null || !job.expiresAt().isAfter(transportMustFinishBy())) {
            // Leave the job for fenced recovery when this attempt cannot finish within its lease.
            throw new StaleClaim();
        }
        return new Handoff(delivery, expiresNanos);
    }

    private List<Intent> items(Claim job, Intent after) {
        if (job.queue() == Queue.DIGEST) {
            return outbox.digestBatch(job.id(), after);
        }
        return after == null ? outbox.immediate(job).stream().toList() : List.of();
    }

    /** Best effort for the first tasks of the email: without a title the email only names the kind of activity. */
    private Map<UUID, String> titles(Claim job) {
        long deadline = System.nanoTime() + TITLE_BUDGET.toNanos();
        var known = new HashMap<UUID, String>();
        try {
            var tasks = items(job, null).stream().collect(Collectors.toMap(Intent::task, Intent::workspace,
                    (first, second) -> first, LinkedHashMap::new));
            for (var task : tasks.entrySet().stream().limit(NotificationDigests.DETAIL_LIMIT).toList()) {
                if (System.nanoTime() - deadline >= 0) {
                    break;
                }
                titles.apply(task.getValue(), task.getKey()).ifPresent(title -> known.put(task.getKey(), title));
            }
        } catch (RuntimeException failure) {
            log.warn("Notification email task titles unavailable");
        }
        return known;
    }

    private Instant transportMustFinishBy() {
        return clock.instant().plus(NotificationSmtpTransport.HANDOFF_BUDGET);
    }

    private Delivery selectEligibleWork(Claim job, Map<UUID, String> known) {
        // The recipient lock orders SMTP handoff decisions with committed mutes and opt-outs.
        String language = preferences.lock(job.recipient()).emailLanguage();
        Instant now = clock.instant();
        if (!outbox.current(job, transportMustFinishBy())) {
            return null;
        }
        if (job.queue() == Queue.IMMEDIATE) {
            var detail = outbox.immediate(job).flatMap(item -> eligibility.currentBoard(item)
                    .map(board -> new Detail(item.category(), board, item.task(), known.get(item.task()))));
            return new Delivery(false, Map.of(), detail.stream().toList(), detail.isPresent() ? 1 : 0, language);
        }
        var counts = new EnumMap<Category, Long>(Category.class);
        var details = new ArrayList<Detail>(NotificationDigests.DETAIL_LIMIT);
        long total = 0;
        Intent cursor = null;
        while (true) {
            var batch = outbox.digestBatch(job.id(), cursor);
            if (batch.isEmpty()) {
                break;
            }
            var boards = eligibility.currentBoards(job.recipient(), batch);
            for (Intent item : batch) {
                var board = boards.get(item.id());
                if (board == null) {
                    outbox.cancelPending(item.id(), now);
                    continue;
                }
                total++;
                counts.merge(item.category(), 1L, Long::sum);
                if (details.size() < NotificationDigests.DETAIL_LIMIT) {
                    details.add(new Detail(item.category(), board, item.task(), known.get(item.task())));
                }
            }
            cursor = batch.getLast();
        }
        return new Delivery(true, Map.copyOf(counts), List.copyOf(details), total, language);
    }

    static Duration retryDelay(int attempts) {
        long base = Math.min(3600, 30L << Math.min(7, Math.max(0, attempts - 1)));
        long jitter = ThreadLocalRandom.current().nextLong(base / 4 + 1);
        return Duration.ofSeconds(Math.min(3600, base + jitter));
    }

    private void record(Claim job, Status result, String uncounted, Instant now, long started) {
        String outcome = switch (result) {
            case PENDING -> uncounted != null ? uncounted : "retry";
            case SENT -> "sent";
            case FAILED -> "failed";
            case CANCELLED -> "suppressed";
            case PROCESSING -> throw new IllegalArgumentException("Unexpected dispatch outcome");
        };
        String mode = job.queue().name().toLowerCase(java.util.Locale.ROOT);
        try {
            metrics.counter("devflow.notification.email", "mode", mode, "outcome", outcome).increment();
            metrics.timer("devflow.notification.email.latency", "mode", mode)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
            metrics.timer("devflow.notification.email.queue.age", "mode", mode)
                    .record(Duration.between(job.queuedAt(), now));
        } catch (RuntimeException exception) {
            log.warn("Notification email metrics unavailable");
        }
        if (result == Status.FAILED) {
            log.warn("Notification email dispatch failed mode={}", mode);
        }
    }
}
