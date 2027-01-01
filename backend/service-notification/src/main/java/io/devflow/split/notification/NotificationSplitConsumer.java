package io.devflow.split.notification;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.CiAnalysisFinishedEvent;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.api.NotificationDetails;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.CiHeldAlertStore;
import io.devflow.notification.internal.DeadlineDigestStore;
import io.devflow.notification.internal.ChatWebhookQueue;
import io.devflow.notification.internal.NotificationDelivery;
import io.devflow.notification.internal.NotificationDetailsJson;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.TaskAlertPayloads;
import io.devflow.split.transport.TransportBrokerAcl;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * T-085 D4 Task 6.3: Durable Notification consumer for Board outbox events.
 *
 * <p>Validates typed JSON payloads strictly (quarantining malformed payloads), quarantines
 * event types without a handler (never committing receipts for them), and performs all scoped
 * Auth/Board reads BEFORE opening the local JDBC write transaction.
 */
public final class NotificationSplitConsumer {

    private static final String CONSUMER = "notification";
    private static final Logger log = LoggerFactory.getLogger(NotificationSplitConsumer.class);
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final DataSource notificationDataSource;
    private final JdbcSplitTransportStore transportStore;
    private final NotificationScopedReadGateway scopedReadGateway;
    private final AlertPush push;
    private final InboxPush inboxPush;
    private final Set<String> handledEventTypes;
    private final boolean queuesEmail;
    private final ChatWebhookQueue chat;
    private final Holding holding;
    private final boolean collectsDeadlines;
    private final AtomicBoolean running = new AtomicBoolean(true);

    /** Alerts about a failed run wait this long for the analysis. Null where no sweep runs, as in a replay. */
    private record Holding(Duration delay, MeterRegistry metrics) {
    }

    /** Called once per new inbox item, after its transaction commits. */
    @FunctionalInterface
    public interface AlertPush {
        void push(String eventType, UUID recipient, UUID board, NotificationResponse notification);

        /** {@code severity} belongs to a deadline alert and is null for every other one. */
        default void push(String eventType, UUID recipient, UUID board, NotificationResponse notification,
                RiskDeadlineFlaggedEvent.Severity severity) {
            push(eventType, recipient, board, notification);
        }
    }

    /** Called once per new inbox item, after its transaction commits. Must neither block nor throw. */
    @FunctionalInterface
    public interface InboxPush {
        void push(UUID recipient, NotificationResponse stored);
    }

    public record InboxItem(UUID id, UUID eventId, UUID recipientId, UUID workspaceId, String type, String title, UUID referenceId) {
    }

    /** Fills the inbox only. Operator replay uses it, so old events never alert a phone or send an email. */
    public NotificationSplitConsumer(
            DataSource notificationDataSource,
            JdbcSplitTransportStore transportStore,
            NotificationScopedReadGateway scopedReadGateway) {
        this(notificationDataSource, transportStore, scopedReadGateway, (type, recipient, board, notification) -> { });
    }

    public NotificationSplitConsumer(
            DataSource notificationDataSource,
            JdbcSplitTransportStore transportStore,
            NotificationScopedReadGateway scopedReadGateway,
            AlertPush push) {
        this(notificationDataSource, transportStore, scopedReadGateway, push, (recipient, stored) -> { },
                SUPPORTED_EVENT_TYPES, false);
    }

    /** The live consumer. It also queues the email of an alert in the transaction that stores the inbox item. */
    public NotificationSplitConsumer(
            DataSource notificationDataSource,
            JdbcSplitTransportStore transportStore,
            NotificationScopedReadGateway scopedReadGateway,
            AlertPush push,
            InboxPush inboxPush) {
        this(notificationDataSource, transportStore, scopedReadGateway, push, inboxPush, SUPPORTED_EVENT_TYPES, true);
    }

    /** {@code handledEventTypes} stands for a build that lacks a handler for a type the broker may already deliver. */
    NotificationSplitConsumer(
            DataSource notificationDataSource,
            JdbcSplitTransportStore transportStore,
            NotificationScopedReadGateway scopedReadGateway,
            AlertPush push,
            InboxPush inboxPush,
            Set<String> handledEventTypes,
            boolean queuesEmail) {
        this(notificationDataSource, transportStore, scopedReadGateway, push, inboxPush, handledEventTypes, queuesEmail,
                null, null, false);
    }

    private NotificationSplitConsumer(
            DataSource notificationDataSource,
            JdbcSplitTransportStore transportStore,
            NotificationScopedReadGateway scopedReadGateway,
            AlertPush push,
            InboxPush inboxPush,
            Set<String> handledEventTypes,
            boolean queuesEmail,
            ChatWebhookQueue chat,
            Holding holding,
            boolean collectsDeadlines) {
        this.collectsDeadlines = collectsDeadlines;
        this.holding = holding;
        this.push = push;
        this.inboxPush = inboxPush;
        this.notificationDataSource = notificationDataSource;
        this.transportStore = transportStore;
        this.scopedReadGateway = scopedReadGateway;
        this.handledEventTypes = Set.copyOf(handledEventTypes);
        this.queuesEmail = queuesEmail;
        this.chat = chat;
    }

    /** The same consumer, which also queues messages for the chat webhooks of the event's workspace. */
    public NotificationSplitConsumer withChat(ChatWebhookQueue queue) {
        return new NotificationSplitConsumer(notificationDataSource, transportStore, scopedReadGateway, push, inboxPush,
                handledEventTypes, queuesEmail, queue, holding, collectsDeadlines);
    }

    /**
     * The same consumer, which holds alerts about failed runs until {@code ci.analysis_finished} arrives or the delay
     * has passed. The caller must run {@link #sendDueCiAlerts}. A delay of zero or less holds nothing new, and what an
     * earlier delay held is still sent.
     */
    public NotificationSplitConsumer holdingCiAlerts(Duration delay, MeterRegistry metrics) {
        return new NotificationSplitConsumer(notificationDataSource, transportStore, scopedReadGateway, push, inboxPush,
                handledEventTypes, queuesEmail, chat,
                new Holding(delay, metrics), collectsDeadlines);
    }

    /** The same consumer, which keeps MEDIUM and LOW deadline alerts for {@code DeadlineDigest} to send. */
    public NotificationSplitConsumer collectingDeadlines() {
        return new NotificationSplitConsumer(notificationDataSource, transportStore, scopedReadGateway, push, inboxPush,
                handledEventTypes, queuesEmail, chat, holding, true);
    }

    public void stop() {
        running.set(false);
    }

    public void start() {
        running.set(true);
    }

    public boolean isRunning() {
        return running.get();
    }

    /**
     * Longest time that one event may wait for Auth and Board. There is only one consumer, so a slow owner must not
     * hold every later alert. A delivery over it is retried. Each parked event that the delivery releases has its own
     * budget: a shared one would fail a long backlog on every attempt, and on the operator's replay as well.
     */
    private static final Duration PREFLIGHT_BUDGET = Duration.ofSeconds(10);

    /** Stored type of an item for a mentioned user. It is not an event: the event is {@code task.commented}. */
    private static final String MENTIONED = "task.comment_mentioned";

    private static final String DEADLINE_RISK = "risk.deadline_flagged";

    private static final Set<String> SUPPORTED_EVENT_TYPES = Set.of(
            "task.assigned", "task.created", "task.status_changed", "task.commented", "task.watcher_subscribed",
            "git.pr_opened", "git.pr_merged", "ci.task_failed", "ci.failure_summarized", "ci.analysis_finished",
            DEADLINE_RISK);

    /**
     * Consumes one supported envelope if running.
     * - Returns {@code null} when stopped (leaves delivery pending, no receipt committed).
     * - Quarantines unsupported event types and malformed payloads (returns {@link ConsumerDeliveryOutcome#QUARANTINED}, no receipt committed).
     * - Performs scoped cross-service reads BEFORE opening the local JDBC write transaction.
     */
    public ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope, Instant now) throws SQLException {
        if (!running.get()) {
            return null;
        }
        String type = envelope.eventType();
        if (!TransportBrokerAcl.isConsumeAuthorized(CONSUMER, envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            return transportStore.consumeInTransaction(CONSUMER, envelope, now, null);
        }
        if (!handledEventTypes.contains(type)) {
            // Requeueing would hold the queue ahead of CI alerts. Keep the event for an audited replay instead.
            transportStore.quarantine(CONSUMER, envelope, "NOTIFICATION_HANDLER_NOT_ENABLED", 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }

        ValidatedNotificationPayload validated;
        try {
            validated = validatePayload(envelope);
        } catch (IllegalArgumentException ex) {
            transportStore.quarantine(CONSUMER, envelope, ex.getMessage(), 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }

        Map<SplitEventEnvelope, ValidatedNotificationPayload> payloads = new LinkedHashMap<>();
        Map<SplitEventEnvelope, Audience> audiences = new HashMap<>();
        payloads.put(envelope, validated);
        Map<SplitEventEnvelope, ChatWebhookQueue.Alert> chats = new HashMap<>();
        for (SplitEventEnvelope parked : transportStore.previewParkedAfter(CONSUMER, envelope)) {
            payloads.put(parked, validatePayload(parked));
        }
        for (var event : payloads.entrySet()) {
            // Held alerts and results ask nobody: membership and task state count when the alert is sent.
            if (event.getValue().finished() != null || isHeld(event.getKey())) {
                audiences.put(event.getKey(), Audience.NOBODY);
                continue;
            }
            var reads = scopedReadGateway.within(PREFLIGHT_BUDGET);
            boolean current = isCurrent(reads, event.getKey(), event.getValue().deadline());
            audiences.put(event.getKey(),
                    current ? resolveAudience(reads, event.getKey(), event.getValue()) : Audience.NOBODY);
            chats.put(event.getKey(), current ? resolveChat(reads, event.getKey(), event.getValue()) : null);
        }
        List<Alert> alerts = new ArrayList<>();
        var outcome = transportStore.consumeInTransaction(CONSUMER, envelope, now, (conn, env) -> {
            var payload = payloads.get(env);
            if (payload == null) {
                // A concurrent delivery parked this event after preflight. Roll back and retry with a fresh view.
                throw new SQLTransientException("Parked notification envelope changed during recipient preflight");
            }
            UUID pipelineId = payload.pipelineId();
            if (payload.finished() != null) {
                finish(conn, env.workspaceId(), pipelineId, payload.finished(), now);
                return;
            }
            if (isHeld(env)) {
                hold(conn, env, payload, now);
                return;
            }
            if ("ci.task_failed".equals(env.eventType()) && held(conn).result(env.workspaceId(), pipelineId)
                    .map(CiHeldAlertStore.Result::repeated).orElse(false)) {
                return;
            }
            if (payload.summary() != null) {
                NotificationCiSummaryProjection.enrich(conn, env.workspaceId(), pipelineId, payload.summary());
                return;
            }
            String summary = pipelineId == null ? null
                    : NotificationCiSummaryProjection.lock(conn, env.workspaceId(), pipelineId);
            var message = chats.get(env);
            if (message != null) {
                chat.queue(conn, message, now);
            }
            var audience = audiences.get(env);
            for (Recipient recipient : audience.recipients()) {
                var alert = persistInboxItem(conn, env, recipient, audience, payload, now, pipelineId, summary, null);
                if (alert != null) {
                    alerts.add(alert);
                }
            }
        });
        announce(alerts);
        return outcome;
    }

    private void announce(List<Alert> alerts) {
        alerts.forEach(alert -> inboxPush.push(alert.recipient(), alert.stored()));
        alerts.stream().filter(alert -> alert.notification() != null).forEach(this::pushToPhone);
    }

    private boolean isHeld(SplitEventEnvelope envelope) {
        return holding != null && holding.delay().isPositive() && "ci.task_failed".equals(envelope.eventType());
    }

    private static CiHeldAlertStore held(Connection conn) {
        return new CiHeldAlertStore(new JdbcTemplate(new SingleConnectionDataSource(conn, true)));
    }

    private void hold(Connection conn, SplitEventEnvelope env, ValidatedNotificationPayload payload, Instant now) {
        var store = held(conn);
        store.lockPipeline(env.workspaceId(), payload.pipelineId());
        var result = store.result(env.workspaceId(), payload.pipelineId());
        if (result.map(CiHeldAlertStore.Result::repeated).orElse(false)) {
            count("repeated", 1);
            return;
        }
        store.hold(new CiHeldAlertStore.Alert(env.eventId(), env.workspaceId(), null, payload.pipelineId(),
                payload.taskId(), env.correlationId(), env.occurredAt(), 0),
                result.isPresent() ? now : now.plus(holding.delay()), now);
    }

    /** A replay keeps the result too, so that a repetition stays silent there. */
    private void finish(Connection conn, UUID workspace, UUID pipeline, CiAnalysisFinishedEvent event, Instant now) {
        var store = held(conn);
        store.lockPipeline(workspace, pipeline);
        count("repeated", store.finish(workspace, pipeline, event.result(), event.repeated(), now));
    }

    /**
     * Sends the held alerts that are due, each exactly once: it leaves the table in the transaction that stores its
     * inbox items. One that fails is due again later.
     */
    public void sendDueCiAlerts(Instant now) {
        if (holding == null || !running.get()) {
            return;
        }
        var store = new CiHeldAlertStore(new JdbcTemplate(notificationDataSource));
        store.forgetOldResults(now);
        for (var held : store.claimDue(now)) {
            try {
                send(held, now);
            } catch (SQLException | RuntimeException failure) {
                log.warn("CI alert send failed eventId={} exceptionType={}", held.eventId(),
                        failure.getClass().getSimpleName());
                count("error", 1);
                store.retry(held, now);
            }
        }
    }

    private void send(CiHeldAlertStore.Alert held, Instant now) throws SQLException {
        var envelope = new SplitEventEnvelope(held.eventId(), "ci.task_failed", SplitEventEnvelope.CURRENT_SCHEMA_VERSION,
                held.occurredAt(), held.correlationId(), held.pipelineId(), held.workspaceId(), held.taskId(),
                "gitci", CONSUMER, 1,
                "{\"pipelineId\":\"" + held.pipelineId() + "\",\"taskId\":\"" + held.taskId() + "\"}");
        var payload = ValidatedNotificationPayload.of(held.taskId(), null, held.pipelineId(), null);
        var reads = scopedReadGateway.within(PREFLIGHT_BUDGET);
        var audience = resolveAudience(reads, envelope, payload);
        var message = resolveChat(reads, envelope, payload);
        List<Alert> alerts = new ArrayList<>();
        var sent = new String[1];
        ErasedWorkspaces.inTransaction(notificationDataSource, conn -> {
            alerts.clear();
            var store = held(conn);
            // Taking the row first makes an erasure and another sweep wait for this transaction.
            if (!store.delete(held.eventId()) || ErasedWorkspaces.contains(conn, held.workspaceId())) {
                return;
            }
            var result = store.result(held.workspaceId(), held.pipelineId());
            if (result.map(CiHeldAlertStore.Result::repeated).orElse(false)) {
                sent[0] = "repeated";
                return;
            }
            String summary = NotificationCiSummaryProjection.lock(conn, held.workspaceId(), held.pipelineId());
            if (message != null) {
                chat.queue(conn, message, now);
            }
            var words = CiHeldAlertStore.words(result.orElse(null));
            for (Recipient recipient : audience.recipients()) {
                var alert = persistInboxItem(
                        conn, envelope, recipient, audience, payload, now, held.pipelineId(), summary, words);
                if (alert != null) {
                    alerts.add(alert);
                }
            }
            sent[0] = audience.recipients().isEmpty() ? "dropped" : result.isPresent() ? "sent" : "timeout";
        });
        if (sent[0] != null) {
            count(sent[0], 1);
        }
        announce(alerts);
    }

    private void count(String result, int amount) {
        if (holding != null && amount > 0) {
            holding.metrics().counter("devflow.notification.held_alert", "result", result).increment(amount);
        }
    }

    private void pushToPhone(Alert alert) {
        if (alert.severity() == null) {
            push.push(alert.eventType(), alert.recipient(), alert.board(), alert.notification());
        } else {
            push.push(alert.eventType(), alert.recipient(), alert.board(), alert.notification(), alert.severity());
        }
    }

    /**
     * A deadline alert may have waited. It counts only while the task is open and has the assignee and the due date
     * that AI judged: a new assignee or date gets its own alert from the next scan.
     */
    private static boolean isCurrent(NotificationScopedReadGateway reads, SplitEventEnvelope envelope,
            TaskAlertPayloads.DeadlineFlagged flagged) {
        return flagged == null || reads.taskDeadline(envelope.workspaceId(), flagged.taskId())
                .filter(now -> flagged.assigneeId().equals(now.assignee()) && flagged.dueDate().equals(now.dueDate()))
                .isPresent();
    }

    /** What the chat webhooks of the workspace get, or null when none wants this event or its task is gone. */
    private ChatWebhookQueue.Alert resolveChat(NotificationScopedReadGateway reads, SplitEventEnvelope envelope,
            ValidatedNotificationPayload validated) {
        if (chat == null || !chat.wanted(notificationDataSource, envelope.eventType(), envelope.workspaceId())) {
            return null;
        }
        UUID workspace = envelope.workspaceId();
        UUID task = envelope.aggregateId();
        UUID board = reads.activeBoardId(workspace, task).orElse(null);
        if (board == null) {
            return null;
        }
        boolean pullRequest = envelope.eventType().startsWith("git.pr_");
        return new ChatWebhookQueue.Alert(envelope.eventType(), envelope.eventId(), envelope.correlationId(), workspace,
                board, task, reads.taskTitle(workspace, task).orElse(null),
                pullRequest ? text(envelope, "repo") : null, pullRequest ? text(envelope, "prUrl") : null,
                validated.deadline() == null ? null : validated.deadline().reason());
    }

    private static String text(SplitEventEnvelope envelope, String field) {
        try {
            return MAPPER.readTree(envelope.payloadJson()).path(field).textValue();
        } catch (JsonProcessingException alreadyValidated) {
            return null;
        }
    }

    /** The stored item, and the text for the phone or null when only the inbox may show it. */
    private record Alert(String eventType, UUID recipient, UUID board, NotificationResponse stored,
            NotificationResponse notification, RiskDeadlineFlaggedEvent.Severity severity) {
    }

    /** {@code alertType} selects the text and the channel: a mention and a comment have separate settings. */
    private record Recipient(UUID user, String alertType, boolean assigned) {
    }

    private record Audience(UUID board, List<Recipient> recipients, String excerpt) {
        private static final Audience NOBODY = new Audience(null, List.of(), null);
    }

    /**
     * @param targetUserId  the assignee of {@code task.assigned} or the watcher of {@code task.watcher_subscribed}
     * @param actorId       who caused the event, when it was a DevFlow user
     * @param actorGithubId who caused a pull request event, as a GitHub account
     */
    private record ValidatedNotificationPayload(UUID taskId, UUID targetUserId, UUID pipelineId, String summary,
            UUID actorId, Long actorGithubId, TaskAlertPayloads.Commented comment,
            TaskAlertPayloads.DeadlineFlagged deadline, CiAnalysisFinishedEvent finished) {

        private static ValidatedNotificationPayload of(UUID taskId, UUID targetUserId, UUID pipelineId, String summary) {
            return new ValidatedNotificationPayload(
                    taskId, targetUserId, pipelineId, summary, null, null, null, null, null);
        }

        private static ValidatedNotificationPayload by(UUID taskId, UUID targetUserId, UUID actorId) {
            return new ValidatedNotificationPayload(
                    taskId, targetUserId, null, null, actorId, null, null, null, null);
        }
    }

    private static ValidatedNotificationPayload validatePayload(SplitEventEnvelope envelope) {
        JsonNode payload;
        try {
            payload = MAPPER.readTree(envelope.payloadJson());
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("MALFORMED_JSON_PAYLOAD");
        }
        if (payload == null || !payload.isObject()) {
            throw new IllegalArgumentException("INVALID_PAYLOAD_OBJECT");
        }

        if ("ci.failure_summarized".equals(envelope.eventType())) {
            UUID pipelineId = parseUuid(payload.path("pipelineId").textValue());
            var task = payload.get("relatedTaskId");
            String summary = payload.path("summary").textValue();
            if (!envelope.aggregateId().equals(pipelineId)
                    || (task != null && !task.isNull() && parseUuid(task.textValue()) == null)
                    || !isValidSummary(summary)) {
                throw new IllegalArgumentException("INVALID_CI_FAILURE_SUMMARY");
            }
            return ValidatedNotificationPayload.of(null, null, pipelineId, summary.strip());
        }
        if ("ci.analysis_finished".equals(envelope.eventType())) {
            return analysisFinished(envelope, payload);
        }
        UUID payloadTaskId = parseUuid(payload.path("taskId").asText(null));
        if (payloadTaskId == null || !payloadTaskId.equals(envelope.aggregateId())) {
            throw new IllegalArgumentException("INVALID_OR_MISMATCHED_TASK_ID");
        }
        String type = envelope.eventType();
        if ("task.created".equals(type)) {
            return ValidatedNotificationPayload.of(payloadTaskId, null, null, null);
        }
        if ("task.assigned".equals(type)) {
            UUID assignee = parseUuid(payload.path("assigneeId").asText(null));
            if (assignee == null) {
                throw new IllegalArgumentException("MISSING_OR_INVALID_ASSIGNEE_ID");
            }
            return ValidatedNotificationPayload.of(payloadTaskId, assignee, null, null);
        }
        if ("ci.task_failed".equals(type)) {
            UUID pipelineId = parseUuid(payload.path("pipelineId").asText(null));
            if (pipelineId == null || !CiTaskFailedEvent.idFor(pipelineId, payloadTaskId).equals(envelope.eventId())) {
                throw new IllegalArgumentException("INVALID_CI_TASK_FAILED_EVENT_ID");
            }
            return ValidatedNotificationPayload.of(payloadTaskId, null, pipelineId, null);
        }
        if ("task.commented".equals(type)) {
            try {
                var comment = TaskAlertPayloads.Commented.parse(payload);
                return new ValidatedNotificationPayload(
                        payloadTaskId, null, null, null, comment.actorId(), null, comment, null, null);
            } catch (IllegalArgumentException broken) {
                throw new IllegalArgumentException("INVALID_TASK_COMMENTED_PAYLOAD");
            }
        }
        if ("task.watcher_subscribed".equals(type)) {
            try {
                var subscribed = TaskAlertPayloads.WatcherSubscribed.parse(payload);
                return ValidatedNotificationPayload.by(payloadTaskId, subscribed.watcherId(), subscribed.actorId());
            } catch (IllegalArgumentException broken) {
                throw new IllegalArgumentException("INVALID_TASK_WATCHER_PAYLOAD");
            }
        }
        if ("task.status_changed".equals(type)) {
            // Absent when a pull request moved the task, and in events from before Board sent it.
            if (!payload.has("actorId")) {
                return ValidatedNotificationPayload.by(payloadTaskId, null, null);
            }
            try {
                return ValidatedNotificationPayload.by(
                        payloadTaskId, null, TaskAlertPayloads.id(payload.get("actorId")));
            } catch (IllegalArgumentException broken) {
                throw new IllegalArgumentException("INVALID_ACTOR_ID");
            }
        }
        if ("git.pr_opened".equals(type) || "git.pr_merged".equals(type)) {
            var github = payload.path("actorGithubId");
            return new ValidatedNotificationPayload(payloadTaskId, null, null, null, null,
                    github.canConvertToLong() && github.isIntegralNumber() && github.longValue() > 0
                            ? github.longValue() : null, null, null, null);
        }
        if (DEADLINE_RISK.equals(type)) {
            try {
                return new ValidatedNotificationPayload(payloadTaskId, null, null, null, null, null, null,
                        TaskAlertPayloads.DeadlineFlagged.parse(payload), null);
            } catch (IllegalArgumentException broken) {
                throw new IllegalArgumentException("INVALID_DEADLINE_RISK_PAYLOAD");
            }
        }
        throw new IllegalArgumentException("UNSUPPORTED_PARKED_EVENT_TYPE");
    }

    private static ValidatedNotificationPayload analysisFinished(SplitEventEnvelope envelope, JsonNode payload) {
        UUID pipelineId = parseUuid(payload.path("pipelineId").textValue());
        var repeated = payload.path("repeated");
        var tasks = new ArrayList<UUID>();
        payload.path("taskIds").forEach(task -> tasks.add(parseUuid(task.textValue())));
        if (pipelineId == null || !pipelineId.equals(envelope.aggregateId())
                || !CiAnalysisFinishedEvent.idFor(pipelineId).equals(envelope.eventId())
                || !envelope.workspaceId().equals(parseUuid(payload.path("workspaceId").textValue()))
                || !repeated.isBoolean() || tasks.isEmpty() || tasks.contains(null)) {
            throw new IllegalArgumentException("INVALID_CI_ANALYSIS_FINISHED");
        }
        try {
            return new ValidatedNotificationPayload(null, null, pipelineId, null, null, null, null, null,
                    new CiAnalysisFinishedEvent(envelope.workspaceId(), pipelineId, tasks,
                            payload.path("result").textValue(), repeated.booleanValue(), envelope.occurredAt()));
        } catch (IllegalArgumentException broken) {
            throw new IllegalArgumentException("INVALID_CI_ANALYSIS_FINISHED");
        }
    }

    private static boolean isValidSummary(String summary) {
        return summary != null && !summary.isBlank() && summary.length() <= 4000
                && !containsHtmlMarkup(summary)
                && summary.codePoints().noneMatch(cp -> (Character.isISOControl(cp) && cp != '\n' && cp != '\t')
                        || Character.getType(cp) == Character.FORMAT);
    }

    private static boolean containsHtmlMarkup(String text) {
        int len = text.length();
        for (int i = 0; i < len - 1; i++) {
            if (text.charAt(i) != '<') {
                continue;
            }
            char next = text.charAt(i + 1);
            if (isAsciiLetter(next) || next == '!' || next == '?') {
                return true;
            }
            if (next == '/' && i + 2 < len && isAsciiLetter(text.charAt(i + 2))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static Audience resolveAudience(NotificationScopedReadGateway reads, SplitEventEnvelope envelope,
            ValidatedNotificationPayload validated) throws SQLTransientException {
        var recipients = resolveRecipients(reads, envelope, validated);
        if (recipients.isEmpty()) {
            return Audience.NOBODY;
        }
        UUID board = reads.activeBoardId(envelope.workspaceId(), validated.taskId()).orElse(null);
        if (board == null) {
            return Audience.NOBODY;
        }
        if (validated.comment() == null) {
            return new Audience(board, recipients, null);
        }
        // Deleted since: there is nothing left to show.
        return reads.commentExcerpt(
                        envelope.workspaceId(), validated.taskId(), validated.comment().commentId())
                .map(excerpt -> new Audience(board, recipients, requirePlainExcerpt(excerpt))).orElse(Audience.NOBODY);
    }

    /** Current members only, each once, without the user who caused the event. */
    private static List<Recipient> resolveRecipients(NotificationScopedReadGateway reads, SplitEventEnvelope envelope,
            ValidatedNotificationPayload validated) throws SQLTransientException {
        String type = envelope.eventType();
        if (validated.summary() != null || "task.created".equals(type)) {
            return List.of();
        }
        UUID workspace = envelope.workspaceId();
        Map<UUID, String> candidates = new LinkedHashMap<>();
        Set<UUID> assigned = new LinkedHashSet<>();
        if ("task.assigned".equals(type)) {
            if (assignees(reads, workspace, validated.taskId()).contains(validated.targetUserId())) {
                candidates.put(validated.targetUserId(), type);
            }
        } else if ("task.watcher_subscribed".equals(type)) {
            if (!validated.targetUserId().equals(validated.actorId())
                    && watchers(reads, workspace, validated.taskId()).contains(validated.targetUserId())) {
                candidates.put(validated.targetUserId(), type);
            }
        } else {
            // A mention comes first, so it wins over the comment alert of the same person.
            if (validated.comment() != null) {
                validated.comment().mentionedUserIds().forEach(user -> candidates.put(user, MENTIONED));
            }
            assigned.addAll(assignees(reads, workspace, validated.taskId()));
            assigned.forEach(user -> candidates.putIfAbsent(user, type));
            watchers(reads, workspace, validated.taskId()).forEach(user -> candidates.putIfAbsent(user, type));
        }
        candidates.remove(null);
        if (candidates.isEmpty()) {
            return List.of();
        }
        UUID actor = validated.actorGithubId() == null ? validated.actorId()
                : reads.userIdByGitHubId(validated.actorGithubId()).orElse(null);
        candidates.remove(actor);
        if (candidates.isEmpty()) {
            return List.of();
        }
        candidates.keySet().retainAll(reads.currentMembers(workspace, candidates.keySet()));
        return candidates.entrySet().stream()
                .map(candidate -> new Recipient(candidate.getKey(), candidate.getValue(),
                        assigned.contains(candidate.getKey()))).toList();
    }

    private static List<UUID> assignees(NotificationScopedReadGateway reads, UUID workspace, UUID task)
            throws SQLTransientException {
        return requireAnswer(reads.currentOrderedAssigneeIds(workspace, task), "assignee");
    }

    private static List<UUID> watchers(NotificationScopedReadGateway reads, UUID workspace, UUID task)
            throws SQLTransientException {
        return requireAnswer(reads.watcherIds(workspace, task), "watcher");
    }

    private static List<UUID> requireAnswer(List<UUID> users, String lookup) throws SQLTransientException {
        if (users == null) {
            throw new SQLTransientException("Notification " + lookup + " lookup returned no result");
        }
        return users;
    }

    /** Board already cleans and shortens the text. An answer outside that contract is never stored or sent. */
    private static String requirePlainExcerpt(String excerpt) {
        if (!TaskAlertPayloads.isExcerpt(excerpt)) {
            throw new IllegalStateException("Comment excerpt breaks its contract");
        }
        return excerpt;
    }

    /** Returns the item to announce after commit, or null when nothing new was stored. */
    private Alert persistInboxItem(Connection conn, SplitEventEnvelope env, Recipient recipient,
            Audience audience, ValidatedNotificationPayload payload, Instant now, UUID pipelineId, String summary,
            CiHeldAlertStore.Words words) throws SQLException {
        var comment = payload.comment();
        UUID recipientId = recipient.user();
        UUID boardId = audience.board();
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO notification_receipts (event_id, recipient_id, received_at)
                VALUES (?, ?, ?)
                ON CONFLICT (event_id, recipient_id) DO NOTHING
                """)) {
            ps.setObject(1, env.eventId());
            ps.setObject(2, recipientId);
            ps.setTimestamp(3, Timestamp.from(now));
            if (ps.executeUpdate() == 0) {
                return null;
            }
        }
        if (queuesEmail) {
            NotificationDelivery.queueEmail(conn, recipient.alertType(), recipientId, env.workspaceId(), boardId,
                    env.aggregateId(), env.eventId(), env.correlationId(), env.occurredAt(), now);
        }
        var decision = NotificationDelivery.decide(
                conn, recipient.alertType(), recipientId, env.workspaceId(), boardId, env.aggregateId());
        if (decision == NotificationDelivery.Decision.WITHHOLD) {
            return null;
        }
        if (payload.deadline() != null && collected(conn, env, recipient, payload.deadline(), now)) {
            return null;
        }
        String type;
        String title;
        String content;
        switch (recipient.alertType()) {
            case "task.assigned" -> {
                type = "TASK_ASSIGNED";
                title = "Task assigned";
                content = "You were assigned to a task.";
            }
            case "task.status_changed" -> {
                type = "task.status_changed";
                title = "Task status changed";
                content = "A linked task moved to a new column.";
            }
            case "git.pr_opened" -> {
                type = "git.pr_opened";
                title = "Pull request opened";
                content = "A pull request linked to your task was opened.";
            }
            case "git.pr_merged" -> {
                type = "git.pr_merged";
                title = "Pull request merged";
                content = "A pull request linked to your task was merged.";
            }
            case "ci.task_failed" -> {
                type = "ci.task_failed";
                title = words == null ? "CI pipeline failed" : words.title();
                content = words == null ? "A CI run failed for a commit linked to your task." : words.content();
            }
            case "task.commented" -> {
                type = "task.commented";
                title = "New task comment";
                content = "A new comment was added to " + comment.taskKey() + ": " + audience.excerpt();
            }
            case MENTIONED -> {
                type = MENTIONED;
                title = "Comment mention";
                content = "You were mentioned in a comment on " + comment.taskKey() + ": " + audience.excerpt();
            }
            case "task.watcher_subscribed" -> {
                type = "task.watcher_subscribed";
                title = "Added as task watcher";
                content = "You were added as a watcher on a task. You will receive updates when it changes.";
            }
            case DEADLINE_RISK -> {
                type = DEADLINE_RISK;
                title = "Deadline at risk";
                content = "Your task has a deadline risk. Open the task to review it.";
            }
            default -> throw new IllegalArgumentException("Unsupported notification event type: " + env.eventType());
        }
        UUID id = UUID.randomUUID();
        var details = payload.deadline() == null ? null : NotificationDetails.of(payload.deadline().reasons());
        var stored = new NotificationResponse(id, env.eventId(), env.workspaceId(), type, title,
                summary != null ? summary : content, env.aggregateId(), false, now, null, details);
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO notifications (
                    id, event_id, recipient_id, workspace_id, type, title, content, reference_id, created_at, ci_pipeline_id,
                    details
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                """)) {
            ps.setObject(1, id);
            ps.setObject(2, env.eventId());
            ps.setObject(3, recipientId);
            ps.setObject(4, env.workspaceId());
            ps.setString(5, type);
            ps.setString(6, title);
            ps.setString(7, stored.content());
            ps.setObject(8, env.aggregateId());
            ps.setTimestamp(9, Timestamp.from(now));
            ps.setObject(10, pipelineId);
            ps.setString(11, NotificationDetailsJson.write(details));
            ps.executeUpdate();
        }
        // The push keeps the fixed text: a stored AI summary can exceed Expo's size limit and lock screens show it.
        var phone = decision == NotificationDelivery.Decision.INBOX_ONLY ? null
                : new NotificationResponse(id, env.eventId(), env.workspaceId(), type, title, content,
                        env.aggregateId(), false, now, null);
        return new Alert(recipient.alertType(), recipientId, boardId, stored, phone, payload.deadline() == null ? null
                : RiskDeadlineFlaggedEvent.Severity.valueOf(payload.deadline().severity()));
    }

    /** True when the alert waits for the digest. A HIGH alert is sent now and takes the place of the waiting one. */
    private boolean collected(Connection conn, SplitEventEnvelope env, Recipient recipient,
            TaskAlertPayloads.DeadlineFlagged deadline, Instant now) {
        var store = new DeadlineDigestStore(new JdbcTemplate(new SingleConnectionDataSource(conn, true)));
        var severity = RiskDeadlineFlaggedEvent.Severity.valueOf(deadline.severity());
        if (severity == RiskDeadlineFlaggedEvent.Severity.HIGH) {
            store.remove(recipient.user(), deadline.taskId());
            return false;
        }
        if (!collectsDeadlines) {
            return false;
        }
        store.add(recipient.user(), env.workspaceId(), deadline.taskId(), deadline.dueDate(), recipient.assigned(),
                severity, deadline.reasons(), now);
        return true;
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public List<InboxItem> listInboxForRecipient(UUID workspaceId, UUID recipientId) throws SQLException {
        List<InboxItem> items = new ArrayList<>();
        try (Connection conn = notificationDataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("""
                        SELECT id, event_id, recipient_id, workspace_id, type, title, reference_id
                        FROM notifications
                        WHERE workspace_id = ? AND recipient_id = ?
                        ORDER BY created_at ASC
                        """)) {
            ps.setObject(1, workspaceId);
            ps.setObject(2, recipientId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    items.add(new InboxItem(
                            rs.getObject(1, UUID.class),
                            rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class),
                            rs.getObject(4, UUID.class),
                            rs.getString(5),
                            rs.getString(6),
                            rs.getObject(7, UUID.class)));
                }
            }
        }
        return items;
    }

    public long countAllNotifications() throws SQLException {
        return countTable("notifications");
    }

    public long countAllReceipts() throws SQLException {
        return countTable("notification_receipts");
    }

    private long countTable(String table) throws SQLException {
        try (Connection conn = notificationDataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement("SELECT count(*) FROM " + table);
                ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
