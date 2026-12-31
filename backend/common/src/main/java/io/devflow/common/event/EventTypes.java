package io.devflow.common.event;

/**
 * Event name constants — the exact strings from the communication contract table in
 * ARCHITECTURE.md Section 4. Publishers/subscribers match on the typed event classes;
 * these names are for logging, serialization, and a future external message broker
 * (ARCHITECTURE.md Section 8).
 */
public final class EventTypes {
    public static final String CI_TASK_FAILED = "ci.task_failed";
    public static final String TASK_ASSIGNED = "task.assigned";
    public static final String CI_FAILURE_RECORDED = "ci.failure_recorded";
    public static final String TASK_REFERENCES_RESOLVE_REQUESTED = "task.references_resolve_requested";
    public static final String TASK_WORKSPACE_CHECK_REQUESTED = "task.workspace_check_requested";
    public static final String TASK_REFERENCES_REMOVED = "task.references_removed";

    /** Synchronous Auth decision request; publisher must fail closed without exactly one response. */
    public static final String WORKSPACE_MEMBERSHIP_CHECK_REQUESTED = "workspace.membership_check_requested";

    /** Published by Board. Consumed by AI service, Notification. */
    public static final String TASK_CREATED = "task.created";

    /** Best-effort after-commit comment alert published by Board. Consumed by Notification. */
    public static final String TASK_COMMENTED = "task.commented";

    /** Published by Board, Git &amp; CI. Consumed by Notification, AI service. */
    public static final String TASK_STATUS_CHANGED = "task.status_changed";

    /** Best-effort after-commit watcher subscription event published by Board. Consumed by Notification. */
    public static final String TASK_WATCHER_SUBSCRIBED = "task.watcher_subscribed";

    /** Published by Git &amp; CI. Consumed by Board. */
    public static final String GIT_COMMIT_LINKED = "git.commit_linked";

    /** Published by Git &amp; CI. Consumed by Board, Notification. */
    public static final String GIT_PR_OPENED = "git.pr_opened";

    /** Published by Git &amp; CI. Consumed by Board, Notification. */
    public static final String GIT_PR_MERGED = "git.pr_merged";

    /** Best-effort after-commit notification published by Git &amp; CI. Consumed by Board for UI refresh. */
    public static final String TASK_GIT_ACTIVITY_CHANGED = "git.task_activity_changed";

    /** Published by Git &amp; CI. Consumed by AI service. */
    public static final String CI_FAILURE_DETECTED = "ci.failure_detected";
    public static final String CI_FAILURE_LOG_READ_REQUESTED = "ci.failure_log_read_requested";

    /** Published by AI service. Consumed by Board, Notification. */
    public static final String CI_FAILURE_SUMMARIZED = "ci.failure_summarized";

    /** The automatic analysis of a failed run ended, with or without a text (ci-ai-flow-redesign). */
    public static final String CI_ANALYSIS_FINISHED = "ci.analysis_finished";

    /** Published by AI service. Consumed by Notification. */
    public static final String RISK_DEADLINE_FLAGGED = "risk.deadline_flagged";

    /** Published by Auth after commit. Consumed by Board. Carries no PII. */
    public static final String USER_ACCOUNT_DELETED = "user.account_deleted";

    /**
     * Published by Auth inside the deletion transaction. Consumed by Board (durable cleanup job), and by Git &amp; CI
     * and AI, which delete their rows for the workspace synchronously inside that transaction.
     */
    public static final String WORKSPACE_DELETED = "workspace.deleted";

    /**
     * Synchronous transactional erasure contract published by Auth during explicit workspace deletion (T-064).
     * Required participants ({@code BOARD}, {@code GITCI}, {@code AI}, {@code NOTIFICATION}) must join the deleting
     * transaction with {@code @Transactional(MANDATORY)} and acknowledge exactly once.
     */
    public static final String WORKSPACE_ERASURE_REQUESTED = "workspace.erasure_requested";

    /**
     * Synchronous Pattern C write-fence request published before workspace-scoped writes outside Auth (T-064).
     * Auth acquires shared {@code WorkspaceLifecycleLock (0x7064)}, checks workspace existence without locking the
     * {@code workspaces} row, and records {@code GRANTED} or {@code DENIED}. Callers must fail closed.
     */
    public static final String WORKSPACE_WRITE_ACCESS_REQUESTED = "workspace.write_access_requested";

    private EventTypes() {
    }
}
