package io.devflow.split.contract.transport;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Authoritative Appendix C classification of all 23 existing DevFlow domain event types
 * for T-085 split transport (design.md §4 & Appendix C).
 */
public enum EventClassification {
    // 5 synchronous private request/decision events (never published to RabbitMQ)
    WORKSPACE_MEMBERSHIP_CHECK_REQUESTED(
            "workspace.membership_check_requested", Pattern.SYNC_DECISION,
            List.of("board", "gitci", "ai"), List.of("auth"), true),
    WORKSPACE_WRITE_ACCESS_REQUESTED(
            "workspace.write_access_requested", Pattern.SYNC_DECISION,
            List.of("board", "gitci", "ai", "notification"), List.of("auth"), true),
    TASK_REFERENCES_RESOLVE_REQUESTED(
            "task.references_resolve_requested", Pattern.SYNC_DECISION,
            List.of("gitci"), List.of("board"), true),
    TASK_WORKSPACE_CHECK_REQUESTED(
            "task.workspace_check_requested", Pattern.SYNC_DECISION,
            List.of("gitci"), List.of("board"), true),
    CI_FAILURE_LOG_READ_REQUESTED(
            "ci.failure_log_read_requested", Pattern.SYNC_DECISION,
            List.of("ai"), List.of("gitci"), true),

    // 3 deferred lifecycle events (cannot emit, consume, or replay in demo)
    WORKSPACE_ERASURE_REQUESTED(
            "workspace.erasure_requested", Pattern.DEFERRED_LIFECYCLE,
            List.of("auth"), List.of("board", "gitci", "ai", "notification"), false),
    WORKSPACE_DELETED(
            "workspace.deleted", Pattern.DEFERRED_LIFECYCLE,
            List.of("auth"), List.of("board", "gitci", "ai", "notification"), false),
    USER_ACCOUNT_DELETED(
            "user.account_deleted", Pattern.DEFERRED_LIFECYCLE,
            List.of("auth"), List.of("board", "notification"), false),

    // 1 local after-commit hint (stays inside GitCI)
    CI_FAILURE_RECORDED(
            "ci.failure_recorded", Pattern.LOCAL_HINT,
            List.of("gitci"), List.of("gitci"), true),

    // 15 distributed events (14 durable outbox + 1 distributed hint)
    TASK_REFERENCES_REMOVED(
            "task.references_removed", Pattern.DISTRIBUTED_OUTBOX,
            List.of("board"), List.of("gitci", "ai"), true),
    TASK_CREATED(
            "task.created", Pattern.DISTRIBUTED_OUTBOX,
            List.of("board"), List.of("ai", "notification"), true),
    TASK_ASSIGNED(
            "task.assigned", Pattern.DISTRIBUTED_OUTBOX,
            List.of("board"), List.of("notification"), true),
    TASK_STATUS_CHANGED(
            "task.status_changed", Pattern.DISTRIBUTED_OUTBOX,
            List.of("board"), List.of("ai", "notification"), true),
    TASK_COMMENTED(
            "task.commented", Pattern.DISTRIBUTED_OUTBOX,
            List.of("board"), List.of("notification"), true),
    TASK_WATCHER_SUBSCRIBED(
            "task.watcher_subscribed", Pattern.DISTRIBUTED_OUTBOX,
            List.of("board"), List.of("notification"), true),
    GIT_COMMIT_LINKED(
            "git.commit_linked", Pattern.DISTRIBUTED_OUTBOX,
            List.of("gitci"), List.of("board"), true),
    GIT_PR_OPENED(
            "git.pr_opened", Pattern.DISTRIBUTED_OUTBOX,
            List.of("gitci"), List.of("board", "notification"), true),
    GIT_PR_MERGED(
            "git.pr_merged", Pattern.DISTRIBUTED_OUTBOX,
            List.of("gitci"), List.of("board", "notification"), true),
    GIT_TASK_ACTIVITY_CHANGED(
            "git.task_activity_changed", Pattern.DISTRIBUTED_HINT,
            List.of("gitci"), List.of("board"), true),
    CI_TASK_FAILED(
            "ci.task_failed", Pattern.DISTRIBUTED_OUTBOX,
            List.of("gitci"), List.of("notification"), true),
    CI_FAILURE_DETECTED(
            "ci.failure_detected", Pattern.DISTRIBUTED_OUTBOX,
            List.of("gitci"), List.of("ai"), true),
    CI_FAILURE_SUMMARIZED(
            "ci.failure_summarized", Pattern.DISTRIBUTED_OUTBOX,
            List.of("ai"), List.of("notification"), true),
    CI_ANALYSIS_FINISHED(
            "ci.analysis_finished", Pattern.DISTRIBUTED_OUTBOX,
            List.of("ai"), List.of("notification"), true),
    RISK_DEADLINE_FLAGGED(
            "risk.deadline_flagged", Pattern.DISTRIBUTED_OUTBOX,
            List.of("ai"), List.of("notification"), true);

    public enum Pattern {
        SYNC_DECISION,
        DEFERRED_LIFECYCLE,
        LOCAL_HINT,
        DISTRIBUTED_OUTBOX,
        DISTRIBUTED_HINT
    }

    private static final Map<String, EventClassification> BY_NAME =
            java.util.Arrays.stream(values())
                    .collect(Collectors.toUnmodifiableMap(EventClassification::wireName, Function.identity()));

    private final String wireName;
    private final Pattern pattern;
    private final List<String> allowedProducers;
    private final List<String> destinations;
    private final boolean allowedInDemo;

    EventClassification(
            String wireName,
            Pattern pattern,
            List<String> allowedProducers,
            List<String> destinations,
            boolean allowedInDemo) {
        this.wireName = wireName;
        this.pattern = pattern;
        this.allowedProducers = List.copyOf(allowedProducers);
        this.destinations = List.copyOf(destinations);
        this.allowedInDemo = allowedInDemo;
    }

    public String wireName() {
        return wireName;
    }

    public Pattern pattern() {
        return pattern;
    }

    public List<String> allowedProducers() {
        return allowedProducers;
    }

    public List<String> destinations() {
        return destinations;
    }

    public boolean allowedInDemo() {
        return allowedInDemo;
    }

    public boolean isDurableBrokerEvent() {
        return pattern == Pattern.DISTRIBUTED_OUTBOX;
    }

    public boolean isDistributed() {
        return pattern == Pattern.DISTRIBUTED_OUTBOX || pattern == Pattern.DISTRIBUTED_HINT;
    }

    public static Optional<EventClassification> findByWireName(String wireName) {
        if (wireName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_NAME.get(wireName.trim()));
    }
}
