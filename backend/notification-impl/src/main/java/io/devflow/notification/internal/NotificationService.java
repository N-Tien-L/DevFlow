package io.devflow.notification.internal;

import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.api.NotificationApi;
import io.devflow.notification.api.NotificationDetails;
import io.devflow.notification.api.NotificationPage;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.api.NotificationPreferences.Category;
import io.devflow.notification.api.NotificationPreferences.EmailMode;
import io.devflow.notification.internal.NotificationEmailStore.Intent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class NotificationService implements NotificationApi, NotificationInbox {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private final NotificationRepository repository;
    private final SimpMessagingTemplate messaging;
    private final MeterRegistry metrics;
    private final TransactionTemplate deliveryTransaction;
    private final NotificationPreferenceStore preferences;
    private final NotificationEmailStore email;
    private final NotificationEmailEligibility eligibility;
    private final NotificationWorkspaceWriteFence writeFence;
    private final ExpoPushDispatcher pushDispatcher;
    private final Clock clock;

    record TaskAlert(UUID recipient, UUID event, UUID workspace, UUID task, Category category,
            UUID correlation, Instant occurredAt, String type, String title, String content, DeadlineRisk risk) {
        TaskAlert(UUID recipient, UUID event, UUID workspace, UUID task, Category category,
                UUID correlation, Instant occurredAt, String type, String title, String content) {
            this(recipient, event, workspace, task, category, correlation, occurredAt, type, title, content, null);
        }

        RiskDeadlineFlaggedEvent.Severity severity() {
            return risk == null ? null : risk.severity();
        }
    }

    /** What belongs to a deadline alert only. Without a {@code collector} every alert is sent at once. */
    record DeadlineRisk(RiskDeadlineFlaggedEvent.Severity severity, List<RiskDeadlineFlaggedEvent.Reason> reasons,
            DeadlineAlertCollector collector) {
    }

    private record Delivered(NotificationResponse notification, UUID board) {
    }

    enum DeliveryRoute { CONFIGURED_CHANNELS, LEGACY_INBOX, LINKED_CI_SUMMARY }

    public NotificationService(NotificationRepository repository, SimpMessagingTemplate messaging,
            MeterRegistry metrics, PlatformTransactionManager transactionManager,
            NotificationPreferenceStore preferences, NotificationEmailStore email, NotificationEmailEligibility eligibility,
            Clock clock) {
        this(repository, messaging, metrics, transactionManager, preferences, email, eligibility, clock,
                NotificationWorkspaceWriteFence.legacyBackwardCompatible(), ExpoPushDispatcher.noop());
    }

    public NotificationService(NotificationRepository repository, SimpMessagingTemplate messaging,
            MeterRegistry metrics, PlatformTransactionManager transactionManager,
            NotificationPreferenceStore preferences, NotificationEmailStore email, NotificationEmailEligibility eligibility,
            Clock clock, NotificationWorkspaceWriteFence writeFence) {
        this(repository, messaging, metrics, transactionManager, preferences, email, eligibility, clock,
                writeFence, ExpoPushDispatcher.noop());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public NotificationService(NotificationRepository repository, SimpMessagingTemplate messaging,
            MeterRegistry metrics, PlatformTransactionManager transactionManager,
            NotificationPreferenceStore preferences, NotificationEmailStore email, NotificationEmailEligibility eligibility,
            Clock clock, NotificationWorkspaceWriteFence writeFence, ExpoPushDispatcher pushDispatcher) {
        this.repository = repository;
        this.messaging = messaging;
        this.metrics = metrics;
        this.preferences = preferences;
        this.email = email;
        this.eligibility = eligibility;
        this.writeFence = writeFence;
        this.pushDispatcher = pushDispatcher;
        this.clock = clock;
        deliveryTransaction = new TransactionTemplate(transactionManager);
        deliveryTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Commits the receipt and both independent channel decisions before publishing any realtime alert. */
    void deliver(TaskAlert alert, DeliveryRoute route) {
        var delivered = deliveryTransaction.execute(status -> {
            if (alert.workspace() != null) {
                writeFence.require(alert.workspace());
            }
            preferences.lock(alert.recipient());
            Instant now = clock.instant();
            var context = eligibility.currentTask(alert.recipient(), alert.workspace(), alert.task());
            if (context.isEmpty() || alert.category() == Category.ASSIGNMENT
                    && !alert.recipient().equals(context.get().assigneeId())) {
                return null;
            }
            UUID board = context.get().boardId();
            // A UUID-linked legacy CI summary may win the inbox race. Leave the receipt for the authoritative CI
            // event so it can still enqueue independent email. An existing receipt suppresses a late summary.
            boolean linkedSummary = route == DeliveryRoute.LINKED_CI_SUMMARY;
            boolean duplicate = linkedSummary ? email.hasReceipt(alert.event(), alert.recipient())
                    : !email.receipt(alert.event(), alert.recipient(), now);
            if (duplicate) {
                return null;
            }
            if (preferences.muted(alert.recipient(), alert.workspace(), board, alert.task())) {
                if (linkedSummary) {
                    email.receipt(alert.event(), alert.recipient(), now);
                }
                recordMetric("devflow.notification.email.suppressed", "muted");
                return null;
            }
            var channel = preferences.channel(alert.recipient(), alert.category());
            if (route == DeliveryRoute.CONFIGURED_CHANNELS && channel.email() != EmailMode.OFF) {
                email.enqueue(alert.event(), new Intent(UUID.randomUUID(), alert.recipient(), alert.workspace(),
                        board, alert.task(), alert.category(), channel.email(), alert.occurredAt(),
                        now, alert.correlation() == null ? alert.event() : alert.correlation()));
            }
            if (!channel.inApp()) {
                return null;
            }
            if (alert.risk() != null && alert.risk().collector() != null && alert.risk().collector().collect(alert, now)) {
                return null;
            }
            var notification = new NotificationResponse(UUID.randomUUID(), alert.event(), alert.workspace(), alert.type(),
                    plainText(alert.title(), 255), plainText(alert.content(), 4000), alert.task(), false, now, null,
                    alert.risk() == null ? null : NotificationDetails.of(alert.risk().reasons()));
            return repository.insert(alert.recipient(), notification) ? new Delivered(notification, board) : null;
        });
        if (delivered != null) {
            push(alert.recipient(), delivered.notification());
            pushDispatcher.dispatch(new ExpoPushDispatcher.PushRequest(alert.recipient(), delivered.notification(),
                    delivered.board(), alert.category(), alert.severity()));
        }
    }

    /** Commit independently of the completed publisher transaction before pushing. */
    public void deliver(UUID recipientId, UUID eventId, UUID workspaceId, UUID taskId,
            String type, String title, String content) {
        Objects.requireNonNull(recipientId);
        Objects.requireNonNull(eventId);
        NotificationResponse notification = new NotificationResponse(UUID.randomUUID(), eventId, workspaceId,
                type, plainText(title, 255), plainText(content, 4000), taskId, false, clock.instant(), null);
        boolean inserted = Boolean.TRUE.equals(deliveryTransaction.execute(status -> {
            if (workspaceId != null) {
                writeFence.require(workspaceId);
            }
            return repository.insert(recipientId, notification);
        }));
        if (!inserted) {
            return;
        }
        push(recipientId, notification);
        pushDispatcher.dispatch(new ExpoPushDispatcher.PushRequest(recipientId, notification, null, null));
    }

    /** A collected deadline alert is stored by {@link DeadlineDigest}. It is never critical in quiet hours. */
    void announceDigest(UUID recipientId, NotificationResponse digest) {
        push(recipientId, digest);
        pushDispatcher.dispatch(new ExpoPushDispatcher.PushRequest(recipientId, digest, Category.DEADLINE_RISK, null));
    }

    private void push(UUID recipientId, NotificationResponse notification) {
        String type = notification.type();
        recordMetric("devflow.notification.delivered", type);
        try {
            messaging.convertAndSendToUser(recipientId.toString(), "/queue/notifications", notification);
        } catch (RuntimeException exception) {
            log.warn("Notification realtime delivery failed type={} exceptionType={}", type,
                    exception.getClass().getSimpleName());
            recordMetric("devflow.notification.realtime.failed", type);
        }
    }

    @Override
    public void sendToUser(UUID userId, String subject, String body) {
        deliver(userId, UUID.randomUUID(), null, null, "system", subject, body);
    }

    @Transactional(readOnly = true)
    public NotificationPage list(UUID userId, int page, int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100) {
            throw new NotificationException(400, "Invalid notification pagination.");
        }
        var rows = repository.list(userId, page, size);
        return new NotificationPage(rows.stream().limit(size).toList(), page, size, rows.size() > size);
    }

    @Transactional(readOnly = true)
    public long unreadCount(UUID userId) { return repository.unreadCount(userId); }

    @Transactional
    public NotificationResponse markRead(UUID userId, UUID id) {
        repository.markRead(userId, id, Instant.now());
        return repository.find(userId, id).orElseThrow(() -> new NotificationException(404, "Notification not found."));
    }

    @Transactional
    public int markAllRead(UUID userId) { return repository.markAllRead(userId, Instant.now()); }

    @Transactional
    public void delete(UUID userId, UUID id) {
        if (repository.deleteOwned(userId, id) == 0) {
            throw new NotificationException(404, "NOTIFICATION_NOT_FOUND", "Notification not found.");
        }
    }

    /** Stored as typed: every channel treats it as text (React, push) or escapes it on output (e-mail). */
    private static String plainText(String value, int maxLength) {
        String lineFeeds = Objects.requireNonNull(value).replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder text = new StringBuilder(lineFeeds.length());
        lineFeeds.codePoints()
                .filter(point -> (!Character.isISOControl(point) || point == '\n' || point == '\t')
                        && Character.getType(point) != Character.FORMAT)
                .forEach(text::appendCodePoint);
        String cleaned = text.toString().strip();
        if (!hasVisibleText(cleaned) || cleaned.length() > maxLength) {
            throw new IllegalArgumentException("Invalid notification text");
        }
        return cleaned;
    }

    private static boolean hasVisibleText(String text) {
        return text.codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
    }

    private void recordMetric(String name, String type) {
        try {
            metrics.counter(name, "type", type).increment();
        } catch (RuntimeException exception) {
            log.warn("Notification metric unavailable type={}", type);
        }
    }
}
