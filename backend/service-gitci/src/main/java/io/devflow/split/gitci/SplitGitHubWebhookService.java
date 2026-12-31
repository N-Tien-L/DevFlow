package io.devflow.split.gitci;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.common.event.CiTaskFailedEvent;
import io.devflow.split.contract.transport.EventClassification;
import io.devflow.split.transport.RemovedTasks;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * T-085 D5 Task 7.2: Signed GitHub webhook ingestion service for {@code service-gitci}.
 *
 * <p>Implements:
 * - Raw-bytes HMAC verification via {@link GitHubRawWebhookVerifier}
 * - Idempotent receipt persistence in {@code github_webhook_receipts}, by delivery ID and by payload
 * - Scoped reference reads via {@link GitCiScopedReadGateway} strictly OUTSIDE write transactions
 * - Atomic writes to {@code git_commits}, {@code pull_requests}, {@code ci_pipelines},
 *   {@code ci_failures}, {@code ci_log_fetch_jobs}, {@code git_domain_event_outbox},
 *   {@code split_ci_task_failed_intents} (including late task links!), and {@code split_transport_deliveries}
 * - Stale PR protection before metadata, links, or outbox writes
 * - Zero external provider calls on the webhook HTTP request path
 */
public final class SplitGitHubWebhookService {

    private static final int MAX_COMMIT_MESSAGE_BYTES = 65_536;
    private static final Logger log = LoggerFactory.getLogger(SplitGitHubWebhookService.class);

    private static final Pattern TASK_REF = Pattern.compile("(?<![\\p{L}\\p{N}_#])#?T-([0-9]{3,4})(?![\\p{L}\\p{N}_])");
    private static final Pattern VALID_SHA = Pattern.compile("^([0-9a-f]{40}|[0-9a-f]{64})$");
    private static final Pattern ALL_ZERO_SHA = Pattern.compile("^0+$");

    private final DataSource gitciDataSource;
    private final GitHubRawWebhookVerifier verifier;
    private final GitCiScopedReadGateway scopedReadGateway;
    private final BiConsumer<UUID, Set<UUID>> activity;
    private final Predicate<UUID> repositoryQuota;
    private volatile boolean signedIngestionEnabled = true;

    public record WebhookOutcome(int httpStatus, String problemCode, String detail, boolean duplicateDelivery) {
        static WebhookOutcome accepted() {
            return new WebhookOutcome(204, null, null, false);
        }

        /** The first answer to a ping, as GitHub shows it to the person who sets up the webhook. */
        static WebhookOutcome pong() {
            return new WebhookOutcome(200, null, null, false);
        }

        static WebhookOutcome duplicate() {
            return new WebhookOutcome(204, null, null, true);
        }

        public static WebhookOutcome error(int status, String code, String detail) {
            return new WebhookOutcome(status, code, detail, false);
        }
    }

    public SplitGitHubWebhookService(
            DataSource gitciDataSource,
            GitHubRawWebhookVerifier verifier,
            GitCiScopedReadGateway scopedReadGateway) {
        this(gitciDataSource, verifier, scopedReadGateway, (workspaceId, taskIds) -> {});
    }

    /**
     * {@code activity} receives the workspace and the tasks whose pull request or CI badge changed, after the commit.
     * Changes that also create a Git event for Board are left out, because Board sends the hint for those.
     */
    public SplitGitHubWebhookService(
            DataSource gitciDataSource,
            GitHubRawWebhookVerifier verifier,
            GitCiScopedReadGateway scopedReadGateway,
            BiConsumer<UUID, Set<UUID>> activity) {
        this(gitciDataSource, verifier, scopedReadGateway, activity, repositoryId -> true);
    }

    /** {@code repositoryQuota} is asked once for each delivery with a valid signature. */
    public SplitGitHubWebhookService(
            DataSource gitciDataSource,
            GitHubRawWebhookVerifier verifier,
            GitCiScopedReadGateway scopedReadGateway,
            BiConsumer<UUID, Set<UUID>> activity,
            Predicate<UUID> repositoryQuota) {
        this.activity = activity;
        this.repositoryQuota = repositoryQuota;
        this.gitciDataSource = gitciDataSource;
        this.verifier = verifier;
        this.scopedReadGateway = scopedReadGateway;
    }

    public void setSignedIngestionEnabled(boolean enabled) {
        this.signedIngestionEnabled = enabled;
    }

    public boolean isSignedIngestionEnabled() {
        return signedIngestionEnabled;
    }

    public WebhookOutcome handleWebhook(
            UUID repositoryId,
            String eventName,
            String deliveryId,
            String signature256,
            String contentType,
            byte[] rawBody,
            Instant now) throws SQLException {
        if (!signedIngestionEnabled) {
            return WebhookOutcome.error(503, "WEBHOOK_INGESTION_DISABLED", "Signed webhook ingestion is disabled");
        }
        WebhookOutcome outcome = attempt(repositoryId, eventName, deliveryId, signature256, contentType, rawBody, now, true);
        if (outcome == null) {
            // The connection changed after the signature check. A rotated secret is still valid for a while and a
            // disconnected repository is not, so check the signature again and decide on the current state.
            outcome = attempt(repositoryId, eventName, deliveryId, signature256, contentType, rawBody, now, false);
        }
        return outcome == null ? unavailable() : outcome;
    }

    /** Null when the connection changed between the signature check and the write. Nothing is stored then. */
    private WebhookOutcome attempt(
            UUID repositoryId, String eventName, String deliveryId, String signature256, String contentType,
            byte[] rawBody, Instant now, boolean countQuota) throws SQLException {
        var verified = verifier.verify(repositoryId, eventName, deliveryId, signature256, contentType, rawBody, now);
        if (verified.signed() && countQuota && !repositoryQuota.test(repositoryId)) {
            return WebhookOutcome.error(429, "WEBHOOK_RATE_LIMITED", "Too many webhook requests");
        }
        if (!verified.ok()) {
            if (verified.signed()) {
                recordFailedAttempt(repositoryId, deliveryId, eventName, now);
            }
            return WebhookOutcome.error(verified.httpStatus(), verified.problemCode(), verified.detail());
        }
        WebhookOutcome outcome;
        try {
            outcome = ingest(verified, eventName, deliveryId, now);
        } catch (RepositoryConnectionChanged changed) {
            return null;
        } catch (DeliveryConflict conflict) {
            outcome = WebhookOutcome.error(409, "WEBHOOK_DELIVERY_CONFLICT", "Delivery ID was used for another payload");
        } catch (SQLException ex) {
            recordFailedAttempt(repositoryId, deliveryId, eventName, now);
            // A lock or statement timeout rolls back the receipt and permits redelivery.
            if ("55P03".equals(ex.getSQLState()) || "57014".equals(ex.getSQLState())) {
                return unavailable();
            }
            throw ex;
        } catch (RuntimeException ex) {
            recordFailedAttempt(repositoryId, deliveryId, eventName, now);
            throw ex;
        }
        if (outcome.problemCode() != null) {
            recordFailedAttempt(repositoryId, deliveryId, eventName, now);
        }
        return outcome;
    }

    private static WebhookOutcome unavailable() {
        return WebhookOutcome.error(503, "WEBHOOK_UNAVAILABLE", "Webhook processing is temporarily unavailable");
    }

    private WebhookOutcome ingest(GitHubRawWebhookVerifier.VerificationResult verified, String eventName,
            String deliveryId, Instant now) throws SQLException {
        var repo = verified.repository();
        JsonNode payload = verified.payload();
        String digest = verified.payloadSha256();
        return switch (eventName) {
            case "ping" -> handlePing(repo, deliveryId, digest, payload, now);
            case "push" -> handlePush(repo, deliveryId, digest, payload, now);
            case "pull_request" -> handlePullRequest(repo, deliveryId, digest, payload, now);
            case "workflow_run" -> handleWorkflowRun(repo, deliveryId, digest, payload, now);
            default -> tryRecordSimpleReceipt(repo, deliveryId, digest, eventName, now)
                    ? WebhookOutcome.accepted() : WebhookOutcome.duplicate();
        };
    }

    /** Proves that the webhook of a new or reconnected repository works, and stores the repository's GitHub ID. */
    private WebhookOutcome handlePing(
            GitHubRawWebhookVerifier.VerifiedRepository repo,
            String deliveryId,
            String payloadSha256,
            JsonNode payload,
            Instant now) throws SQLException {
        if (!payload.path("zen").isTextual() || !payload.path("hook_id").isIntegralNumber()) {
            return WebhookOutcome.error(400, "WEBHOOK_INVALID_PAYLOAD", "Invalid ping payload");
        }
        boolean bind = repo.remoteRepoId() == null;
        JsonNode remote = payload.path("repository");
        if (bind && !repo.repoName().equalsIgnoreCase(remote.path("full_name").asText(""))) {
            return WebhookOutcome.error(401, "WEBHOOK_UNAUTHORIZED", "Webhook repository mismatch");
        }
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                lockRepositoryForWrite(conn, repo);
                if (bind) {
                    try (PreparedStatement ps = conn.prepareStatement("""
                            UPDATE repositories SET remote_repo_id = ?, updated_at = CURRENT_TIMESTAMP
                            WHERE id = ? AND remote_repo_id IS NULL
                            """)) {
                        ps.setString(1, Long.toString(remote.path("id").longValue()));
                        ps.setObject(2, repo.repositoryId());
                        ps.executeUpdate();
                    }
                }
                // After a reconnect GitHub may resend the ping it already sent, so a known body still binds.
                boolean inserted = insertProcessingReceipt(
                        conn, repo.repositoryId(), deliveryId, payloadSha256, "ping", now);
                if (inserted) {
                    completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "ping", now);
                }
                conn.commit();
                return bind || inserted ? WebhookOutcome.pong() : WebhookOutcome.duplicate();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private WebhookOutcome handlePush(
            GitHubRawWebhookVerifier.VerifiedRepository repo,
            String deliveryId,
            String payloadSha256,
            JsonNode payload,
            Instant now) throws SQLException {
        String ref = payload.path("ref").asText("");
        String branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
        JsonNode commitsNode = payload.path("commits");
        if (!commitsNode.isArray()) {
            return WebhookOutcome.error(400, "GIT_INVALID_PAYLOAD", "Push commits array is required");
        }
        if (payload.has("size") && payload.path("size").isIntegralNumber()
                && payload.path("size").asInt() > commitsNode.size()) {
            return WebhookOutcome.error(422, "GIT_INCOMPLETE_PUSH", "Push payload omits commits");
        }

        record ParsedCommit(String sha, String message, String authorName, Instant committedAt,
                            List<String> messageKeys, List<String> branchKeys) {
        }

        List<String> branchKeys = parseTaskKeys(branch);
        List<ParsedCommit> parsedCommits = new ArrayList<>();
        Set<String> allKeys = new LinkedHashSet<>(branchKeys);
        for (JsonNode c : commitsNode) {
            String sha = c.path("id").asText("").trim().toLowerCase(Locale.ROOT);
            if (!VALID_SHA.matcher(sha).matches() || ALL_ZERO_SHA.matcher(sha).matches()) {
                return WebhookOutcome.error(400, "GIT_INVALID_PAYLOAD", "Invalid commit SHA");
            }
            // The table refuses more, and one long message must not lose the whole push.
            String message = limitBytes(c.path("message").asText(""), MAX_COMMIT_MESSAGE_BYTES);
            String author = c.path("author").path("username").asText(
                    c.path("author").path("name").asText(null));
            Instant committedAt = parseInstant(c.path("timestamp").asText(null), now);
            List<String> msgKeys = parseTaskKeys(message);
            allKeys.addAll(msgKeys);
            parsedCommits.add(new ParsedCommit(sha, message, truncate(author, 39), committedAt, msgKeys, branchKeys));
        }

        if (allKeys.size() > GitCiScopedReadGateway.MAX_BATCH_SIZE) {
            return WebhookOutcome.error(422, "GIT_REFERENCE_LIMIT", "Push names too many tasks");
        }

        // Scoped Board reference read strictly OUTSIDE local JDBC write transaction (design.md §2)
        Map<String, GitCiScopedReadGateway.ResolvedTaskRef> resolved = allKeys.isEmpty()
                ? Map.of()
                : scopedReadGateway.resolveTaskReferences(
                        repo.workspaceId(), repo.boardId(), List.copyOf(allKeys));

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            conn.setAutoCommit(false);
            try {
                lockRepositoryForWrite(conn, repo);
                if (!insertProcessingReceipt(conn, repo.repositoryId(), deliveryId, payloadSha256, "push", now)) {
                    conn.commit();
                    return WebhookOutcome.duplicate();
                }

                Map<String, GitCiScopedReadGateway.ResolvedTaskRef> live = lockLiveTasks(
                        conn, repo.workspaceId(), resolved, Set.of());
                lockCommits(conn, repo.repositoryId(), parsedCommits.stream().map(ParsedCommit::sha).toList());
                UUID correlationId = UUID.randomUUID();
                for (ParsedCommit commit : parsedCommits) {
                    UUID commitId = upsertCommit(conn, repo.repositoryId(), commit.sha(),
                            commit.message(), commit.authorName(), commit.committedAt());

                    Map<UUID, String> taskSources = new LinkedHashMap<>();
                    for (String k : commit.messageKeys()) {
                        var refTask = live.get(k);
                        if (isLinkable(repo, refTask)) {
                            taskSources.putIfAbsent(refTask.taskId(), "MESSAGE");
                        }
                    }
                    for (String k : commit.branchKeys()) {
                        var refTask = live.get(k);
                        if (isLinkable(repo, refTask)) {
                            taskSources.putIfAbsent(refTask.taskId(), "BRANCH");
                        }
                    }

                    for (var entry : taskSources.entrySet()) {
                        UUID taskId = entry.getKey();
                        boolean linked = insertCommitTaskLink(conn, commitId, taskId, entry.getValue());
                        if (linked) {
                            enqueueGitDomainOutbox(
                                    conn, repo.repositoryId(), repo.workspaceId(), taskId,
                                    "git.commit_linked", commit.sha(), repo.repoName(),
                                    null, commit.authorName(), null, commit.committedAt());
                            // Late task link: if a FAILED CI pipeline already exists for this SHA, emit durable ci.task_failed intent!
                            enqueueLateCiTaskFailedIntents(conn, repo, commit.sha(), List.of(taskId), correlationId);
                        }
                    }
                    syncCommitSingleTaskMirror(conn, commitId);
                }

                completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "push", now);
                conn.commit();
                return WebhookOutcome.accepted();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private WebhookOutcome handlePullRequest(
            GitHubRawWebhookVerifier.VerifiedRepository repo,
            String deliveryId,
            String payloadSha256,
            JsonNode payload,
            Instant now) throws SQLException {
        String action = payload.path("action").asText("").trim().toLowerCase(Locale.ROOT);
        JsonNode pr = payload.path("pull_request");
        if (!pr.isObject() || !pr.path("number").isIntegralNumber() || pr.path("number").asInt() <= 0) {
            return WebhookOutcome.error(400, "GIT_INVALID_PAYLOAD", "Invalid pull_request payload");
        }
        int prNumber = pr.path("number").asInt();
        String title = pr.path("title").asText("").trim();
        String sourceBranch = pr.path("head").path("ref").asText("").trim();
        String targetBranch = pr.path("base").path("ref").asText("").trim();
        String headShaRaw = pr.path("head").path("sha").asText("").trim().toLowerCase(Locale.ROOT);
        String headSha = VALID_SHA.matcher(headShaRaw).matches() && !ALL_ZERO_SHA.matcher(headShaRaw).matches()
                ? headShaRaw : null;
        String prUrl = pr.path("html_url").asText("https://github.com/" + repo.repoName() + "/pull/" + prNumber);
        boolean merged = pr.path("merged").asBoolean(false);
        String state = pr.path("state").asText("open").trim().toLowerCase(Locale.ROOT);
        Instant providerUpdatedAt = parseInstant(pr.path("updated_at").asText(null), null);
        Instant occurredAt = providerUpdatedAt == null ? now : providerUpdatedAt;

        String incomingStatus = merged ? "MERGED" : ("closed".equals(state) ? "CLOSED" : "OPEN");

        List<String> titleKeys = parseTaskKeys(title);
        List<String> branchKeys = parseTaskKeys(sourceBranch);
        Set<String> allKeys = new LinkedHashSet<>(titleKeys);
        allKeys.addAll(branchKeys);

        // Scoped Board & Auth reads strictly OUTSIDE write transaction
        Map<String, GitCiScopedReadGateway.ResolvedTaskRef> resolved = allKeys.isEmpty()
                ? Map.of()
                : scopedReadGateway.resolveTaskReferences(
                        repo.workspaceId(), repo.boardId(), List.copyOf(allKeys));

        Long actorGithubId = null;
        JsonNode senderId = payload.path("sender").path("id");
        if (senderId.isIntegralNumber() && senderId.asLong() > 0) {
            long ghId = senderId.asLong();
            try {
                var boundUser = scopedReadGateway.findUserIdByGitHubId(ghId);
                if (boundUser.isPresent()
                        && scopedReadGateway.isWorkspaceMember(repo.workspaceId(), boundUser.get())) {
                    actorGithubId = ghId;
                }
            } catch (RuntimeException unavailable) {
                // The name is attribution only. GitHub does not send a refused delivery again by itself.
                log.warn("Pull request accepted without its actor exceptionType={}",
                        unavailable.getClass().getSimpleName());
            }
        }

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            conn.setAutoCommit(false);
            try {
                lockRepositoryForWrite(conn, repo);
                if (!insertProcessingReceipt(conn, repo.repositoryId(), deliveryId, payloadSha256, "pull_request", now)) {
                    conn.commit();
                    return WebhookOutcome.duplicate();
                }

                // A new head can fail the runs of tasks that only the stored links name.
                Map<String, GitCiScopedReadGateway.ResolvedTaskRef> live = lockLiveTasks(
                        conn, repo.workspaceId(), resolved, findPullRequestTasks(conn, repo.repositoryId(), prNumber));
                PullRequestState previous = findExistingPr(conn, repo.repositoryId(), prNumber);
                if (previous != null && previous.shouldIgnore(incomingStatus, providerUpdatedAt)) {
                    completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "pull_request", now);
                    conn.commit();
                    return WebhookOutcome.accepted();
                }

                PersistedPullRequest persisted = upsertPullRequest(
                        conn, repo.repositoryId(), prNumber, title, sourceBranch, targetBranch,
                        incomingStatus, prUrl, providerUpdatedAt, headSha, occurredAt);

                Map<UUID, String> taskSources = new LinkedHashMap<>();
                for (String k : titleKeys) {
                    var refTask = live.get(k);
                    if (isLinkable(repo, refTask)) {
                        taskSources.putIfAbsent(refTask.taskId(), "TITLE");
                    }
                }
                for (String k : branchKeys) {
                    var refTask = live.get(k);
                    if (isLinkable(repo, refTask)) {
                        taskSources.putIfAbsent(refTask.taskId(), "BRANCH");
                    }
                }

                for (var entry : taskSources.entrySet()) {
                    insertPrTaskLink(conn, persisted.id(), entry.getKey(), entry.getValue());
                }
                if (persisted.headSha() != null) {
                    boolean headChanged = previous != null && !persisted.headSha().equals(previous.headSha());
                    Collection<UUID> affectedTasks = headChanged
                            ? findPullRequestTasks(conn, persisted.id()) : taskSources.keySet();
                    enqueueLateCiTaskFailedIntents(conn, repo, persisted.headSha(), affectedTasks, UUID.randomUUID());
                }
                syncPrSingleTaskMirror(conn, persisted.id());

                String outboxEventType = null;
                if (previous == null && "opened".equals(action)) {
                    outboxEventType = "git.pr_opened";
                } else if ("closed".equals(action) && merged
                        && (previous == null || !"MERGED".equals(previous.status()))) {
                    outboxEventType = "git.pr_merged";
                }

                if (outboxEventType != null) {
                    for (UUID taskId : taskSources.keySet()) {
                        enqueueGitDomainOutbox(
                                conn, repo.repositoryId(), repo.workspaceId(), taskId,
                                outboxEventType, "pr:" + prNumber, repo.repoName(),
                                prUrl, null, actorGithubId, occurredAt);
                    }
                }
                Set<UUID> changedTasks = new LinkedHashSet<>(findPullRequestTasks(conn, persisted.id()));
                if (outboxEventType != null) {
                    changedTasks.removeAll(taskSources.keySet());
                }

                completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "pull_request", now);
                conn.commit();
                reportActivity(repo.workspaceId(), changedTasks);
                return WebhookOutcome.accepted();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private WebhookOutcome handleWorkflowRun(
            GitHubRawWebhookVerifier.VerifiedRepository repo,
            String deliveryId,
            String payloadSha256,
            JsonNode payload,
            Instant now) throws SQLException {
        String action = payload.path("action").asText("").trim().toLowerCase(Locale.ROOT);
        if (!"completed".equals(action)) {
            if (tryRecordSimpleReceipt(repo, deliveryId, payloadSha256, "workflow_run", now)) {
                return WebhookOutcome.accepted();
            }
            return WebhookOutcome.duplicate();
        }

        JsonNode wr = payload.path("workflow_run");
        if (!wr.isObject() || !wr.path("id").isIntegralNumber() || wr.path("id").asLong() <= 0
                || !wr.path("run_attempt").isIntegralNumber() || wr.path("run_attempt").asInt() <= 0) {
            return WebhookOutcome.error(400, "CI_INVALID_PAYLOAD", "workflow_run id and integral run_attempt required");
        }
        String providerRunId = String.valueOf(wr.path("id").asLong());
        int runAttempt = wr.path("run_attempt").asInt();
        String headSha = wr.path("head_sha").asText("").trim().toLowerCase(Locale.ROOT);
        if (!VALID_SHA.matcher(headSha).matches() || ALL_ZERO_SHA.matcher(headSha).matches()) {
            return WebhookOutcome.error(400, "CI_INVALID_PAYLOAD", "Invalid workflow_run head_sha");
        }
        String headBranch = wr.path("head_branch").isNull() || wr.path("head_branch").asText("").isBlank()
                ? null : wr.path("head_branch").asText().trim();
        String conclusion = wr.path("conclusion").asText("").trim().toLowerCase(Locale.ROOT);
        String mappedStatus = mapConclusion(conclusion);
        Instant updatedAt = parseInstant(wr.path("updated_at").asText(null), now);
        Instant startedAt = parseInstant(wr.path("run_started_at").asText(null), null);

        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            conn.setAutoCommit(false);
            try {
                lockRepositoryForWrite(conn, repo);
                if (!insertProcessingReceipt(conn, repo.repositoryId(), deliveryId, payloadSha256, "workflow_run", now)) {
                    conn.commit();
                    return WebhookOutcome.duplicate();
                }

                // Check existing pipeline for ordering & terminal conflict
                UUID existingPipelineId = null;
                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT id, status, branch, provider_updated_at
                        FROM ci_pipelines
                        WHERE repository_id = ? AND pipeline_id = ? AND run_attempt = ?
                        FOR UPDATE
                        """)) {
                    ps.setObject(1, repo.repositoryId());
                    ps.setString(2, providerRunId);
                    ps.setInt(3, runAttempt);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            existingPipelineId = rs.getObject(1, UUID.class);
                            String existingStatus = rs.getString(2);
                            String existingBranch = rs.getString(3);
                            Timestamp existingUpdatedTs = rs.getTimestamp(4);
                            Instant existingUpdated = existingUpdatedTs == null ? null : existingUpdatedTs.toInstant();
                            if (existingUpdated != null && updatedAt.isBefore(existingUpdated)) {
                                // Stale update -> ignore idempotently
                                completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "workflow_run", now);
                                conn.commit();
                                return WebhookOutcome.accepted();
                            }
                            boolean sameTerminal = mappedStatus.equals(existingStatus)
                                    && java.util.Objects.equals(headBranch, existingBranch);
                            if (!sameTerminal) {
                                conn.rollback();
                                return WebhookOutcome.error(409, "CI_TERMINAL_CONFLICT",
                                        "Conflicting terminal workflow_run state");
                            }
                            completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "workflow_run", now);
                            conn.commit();
                            return WebhookOutcome.accepted();
                        }
                    }
                }

                UUID pipelineId;
                try (PreparedStatement ps = conn.prepareStatement("""
                        INSERT INTO ci_pipelines (
                            repository_id, pipeline_id, run_attempt, commit_sha, branch,
                            status, provider_status, provider_conclusion, started_at, finished_at, provider_updated_at,
                            workflow_id
                        ) VALUES (?, ?, ?, ?, ?, ?, 'completed', ?, ?, ?, ?, ?)
                        RETURNING id
                        """)) {
                    ps.setObject(1, repo.repositoryId());
                    ps.setString(2, providerRunId);
                    ps.setInt(3, runAttempt);
                    ps.setString(4, headSha);
                    ps.setString(5, headBranch);
                    ps.setString(6, mappedStatus);
                    ps.setString(7, conclusion.isEmpty() ? null : conclusion);
                    ps.setTimestamp(8, startedAt == null ? null : Timestamp.from(startedAt));
                    ps.setTimestamp(9, Timestamp.from(updatedAt));
                    ps.setTimestamp(10, Timestamp.from(updatedAt));
                    JsonNode workflow = wr.path("workflow_id");
                    ps.setObject(11, workflow.isIntegralNumber() && workflow.canConvertToLong()
                            && workflow.longValue() > 0 ? workflow.longValue() : null, java.sql.Types.BIGINT);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        pipelineId = rs.getObject(1, UUID.class);
                    }
                }

                Set<UUID> linkedTasks = findLinkedTasksForCommitSha(conn, repo.repositoryId(), headSha);
                linkedTasks.removeAll(RemovedTasks.lock(conn, repo.workspaceId(), linkedTasks));
                if ("FAILED".equals(mappedStatus)) {
                    UUID failureId;
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO ci_failures (
                                pipeline_id, failure_key, stage_name, job_name, log_status
                            ) VALUES (?, 'workflow-run', 'workflow', 'workflow_run', 'PENDING')
                            RETURNING id
                            """)) {
                        ps.setObject(1, pipelineId);
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            failureId = rs.getObject(1, UUID.class);
                        }
                    }

                    // Durable log fetch job — external provider is NEVER called during webhook HTTP request!
                    try (PreparedStatement ps = conn.prepareStatement("""
                            INSERT INTO ci_log_fetch_jobs (pipeline_id, failure_id, status, next_attempt_at)
                            VALUES (?, ?, 'PENDING', ?)
                            ON CONFLICT (pipeline_id) DO NOTHING
                            """)) {
                        ps.setObject(1, pipelineId);
                        ps.setObject(2, failureId);
                        ps.setTimestamp(3, Timestamp.from(now));
                        ps.executeUpdate();
                    }

                    // Persist durable per-task ci.task_failed intents alongside ci_failed_task_links
                    UUID correlationId = UUID.randomUUID();
                    for (UUID taskId : linkedTasks) {
                        persistCiTaskFailedIntent(
                                conn, pipelineId, taskId, repo.repositoryId(), repo.workspaceId(),
                                providerRunId, runAttempt, repo.repoName(), headSha,
                                correlationId, pipelineId, updatedAt);
                    }
                }

                completeReceiptAndAttempt(conn, repo.repositoryId(), deliveryId, "workflow_run", now);
                conn.commit();
                reportActivity(repo.workspaceId(), linkedTasks);
                return WebhookOutcome.accepted();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    /** Only after the commit. Live views are best effort, so this can never fail an accepted webhook. */
    private void reportActivity(UUID workspaceId, Set<UUID> taskIds) {
        if (taskIds.isEmpty()) {
            return;
        }
        try {
            activity.accept(workspaceId, taskIds);
        } catch (RuntimeException failed) {
            log.warn("Git activity hint failed exceptionType={}", failed.getClass().getSimpleName());
        }
    }

    private static void enqueueLateCiTaskFailedIntents(
            Connection conn,
            GitHubRawWebhookVerifier.VerifiedRepository repo,
            String commitSha,
            Collection<UUID> taskIds,
            UUID correlationId) throws SQLException {
        if (taskIds.isEmpty()) {
            return;
        }
        List<FailedPipelineRef> failedPipelines = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, pipeline_id, run_attempt, COALESCE(provider_updated_at, created_at)
                FROM ci_pipelines
                WHERE repository_id = ? AND commit_sha = ? AND status = 'FAILED'
                ORDER BY created_at ASC
                """)) {
            ps.setObject(1, repo.repositoryId());
            ps.setString(2, commitSha);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    failedPipelines.add(new FailedPipelineRef(
                            rs.getObject(1, UUID.class),
                            rs.getString(2),
                            rs.getInt(3),
                            rs.getTimestamp(4).toInstant()));
                }
            }
        }
        for (UUID taskId : taskIds) {
            for (FailedPipelineRef fp : failedPipelines) {
                persistCiTaskFailedIntent(
                        conn, fp.pipelineId(), taskId, repo.repositoryId(), repo.workspaceId(),
                        fp.providerRunId(), fp.runAttempt(), repo.repoName(), commitSha,
                        correlationId, fp.pipelineId(), fp.occurredAt());
            }
        }
    }

    private record FailedPipelineRef(UUID pipelineId, String providerRunId, int runAttempt, Instant occurredAt) {
    }

    private static void persistCiTaskFailedIntent(
            Connection conn,
            UUID pipelineId,
            UUID taskId,
            UUID repositoryId,
            UUID workspaceId,
            String providerRunId,
            int runAttempt,
            String repoName,
            String commitSha,
            UUID correlationId,
            UUID causationId,
            Instant occurredAt) throws SQLException {
        int linkInserted;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO ci_failed_task_links (pipeline_id, task_id)
                VALUES (?, ?)
                ON CONFLICT (pipeline_id, task_id) DO NOTHING
                """)) {
            ps.setObject(1, pipelineId);
            ps.setObject(2, taskId);
            linkInserted = ps.executeUpdate();
        }
        if (linkInserted == 0) {
            return;
        }
        UUID eventId = CiTaskFailedEvent.idFor(pipelineId, taskId);
        int intentInserted;
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_ci_task_failed_intents (
                    event_id, pipeline_id, task_id, repository_id, workspace_id,
                    provider_run_id, run_attempt, repo, commit_sha,
                    correlation_id, causation_id, occurred_at, status
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING')
                ON CONFLICT (pipeline_id, task_id) DO NOTHING
                """)) {
            ps.setObject(1, eventId);
            ps.setObject(2, pipelineId);
            ps.setObject(3, taskId);
            ps.setObject(4, repositoryId);
            ps.setObject(5, workspaceId);
            ps.setString(6, providerRunId);
            ps.setInt(7, runAttempt);
            ps.setString(8, repoName);
            ps.setString(9, commitSha);
            ps.setObject(10, correlationId);
            ps.setObject(11, causationId);
            ps.setTimestamp(12, Timestamp.from(occurredAt));
            intentInserted = ps.executeUpdate();
        }
        if (intentInserted > 0) {
            long seq = nextSequence(conn, "gitci", workspaceId, taskId, "notification");
            insertDeliveryRow(conn, eventId, "notification", seq);
        }
    }

    private static void enqueueGitDomainOutbox(
            Connection conn,
            UUID repositoryId,
            UUID workspaceId,
            UUID taskId,
            String eventType,
            String gitObjectKey,
            String repoName,
            String prUrl,
            String author,
            Long actorGithubId,
            Instant occurredAt) throws SQLException {
        UUID eventId = UUID.randomUUID();
        EventClassification classification = EventClassification.findByWireName(eventType)
                .orElseThrow(() -> new IllegalArgumentException("Unknown eventType: " + eventType));

        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO git_domain_event_outbox (
                    id, repository_id, task_id, event_type, git_object_key,
                    repo, pr_url, author, occurred_at, status, workspace_id, actor_github_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?)
                """)) {
            ps.setObject(1, eventId);
            ps.setObject(2, repositoryId);
            ps.setObject(3, taskId);
            ps.setString(4, eventType);
            ps.setString(5, gitObjectKey);
            ps.setString(6, repoName);
            ps.setString(7, prUrl);
            ps.setString(8, author);
            ps.setTimestamp(9, Timestamp.from(occurredAt));
            ps.setObject(10, workspaceId);
            if (actorGithubId == null) {
                ps.setNull(11, java.sql.Types.BIGINT);
            } else {
                ps.setLong(11, actorGithubId);
            }
            ps.executeUpdate();
        }

        for (String destination : classification.destinations()) {
            long seq = nextSequence(conn, "gitci", workspaceId, taskId, destination);
            insertDeliveryRow(conn, eventId, destination, seq);
        }
    }

    static long nextSequence(
            Connection conn, String producer, UUID workspaceId, UUID aggregateId, String destination)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_sequences (producer, workspace_id, aggregate_id, destination, last_sequence)
                VALUES (?, ?, ?, ?, 1)
                ON CONFLICT (producer, workspace_id, aggregate_id, destination)
                DO UPDATE SET last_sequence = split_transport_sequences.last_sequence + 1
                RETURNING last_sequence
                """)) {
            ps.setString(1, producer);
            ps.setObject(2, workspaceId);
            ps.setObject(3, aggregateId);
            ps.setString(4, destination);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    static void insertDeliveryRow(Connection conn, UUID eventId, String destination, long sequence) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO split_transport_deliveries (event_id, destination, sequence_number, status)
                VALUES (?, ?, ?, 'PENDING')
                ON CONFLICT (event_id, destination) DO NOTHING
                """)) {
            ps.setObject(1, eventId);
            ps.setString(2, destination);
            ps.setLong(3, sequence);
            ps.executeUpdate();
        }
    }

    private static Set<UUID> findLinkedTasksForCommitSha(Connection conn, UUID repositoryId, String sha)
            throws SQLException {
        Set<UUID> tasks = new LinkedHashSet<>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT DISTINCT l.task_id
                FROM git_commit_task_links l
                JOIN git_commits c ON c.id = l.commit_id
                WHERE c.repository_id = ? AND c.sha = ?
                UNION
                SELECT DISTINCT pl.task_id
                FROM git_pull_request_task_links pl
                JOIN pull_requests pr ON pr.id = pl.pull_request_id
                WHERE pr.repository_id = ? AND pr.head_sha = ?
                """)) {
            ps.setObject(1, repositoryId);
            ps.setString(2, sha);
            ps.setObject(3, repositoryId);
            ps.setString(4, sha);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tasks.add(rs.getObject(1, UUID.class));
                }
            }
        }
        return tasks;
    }

    private static boolean isLinkable(
            GitHubRawWebhookVerifier.VerifiedRepository repo,
            GitCiScopedReadGateway.ResolvedTaskRef ref) {
        return ref != null
                && !ref.archived()
                && repo.workspaceId().equals(ref.workspaceId())
                && (repo.boardId() == null || repo.boardId().equals(ref.boardId()));
    }

    /**
     * Board resolved the tasks before this transaction, so one of them can be deleted by now. Such a task gets no link
     * and no event. The locks come before the commit and pull request rows, as in
     * {@link GitCiTaskRemovalConsumer}.
     */
    private static Map<String, GitCiScopedReadGateway.ResolvedTaskRef> lockLiveTasks(
            Connection conn, UUID workspaceId, Map<String, GitCiScopedReadGateway.ResolvedTaskRef> resolved,
            Collection<UUID> linked) throws SQLException {
        Set<UUID> tasks = new LinkedHashSet<>(linked);
        resolved.values().forEach(ref -> tasks.add(ref.taskId()));
        Set<UUID> removed = RemovedTasks.lock(conn, workspaceId, tasks);
        Map<String, GitCiScopedReadGateway.ResolvedTaskRef> live = new LinkedHashMap<>(resolved);
        live.values().removeIf(ref -> removed.contains(ref.taskId()));
        return live;
    }

    /** In ID order, because a push names its commits in any order and the cleanup of a task locks several too. */
    private static void lockCommits(Connection conn, UUID repositoryId, List<String> shas) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id FROM git_commits WHERE repository_id = ? AND sha = ANY(?) ORDER BY id FOR NO KEY UPDATE
                """)) {
            ps.setObject(1, repositoryId);
            ps.setArray(2, conn.createArrayOf("text", shas.toArray()));
            ps.executeQuery().close();
        }
    }

    private static void lockRepositoryForWrite(Connection conn, GitHubRawWebhookVerifier.VerifiedRepository repo)
            throws SQLException {
        // Serialize before receipts and link discovery so the next writer sees the committed pipeline or links.
        // Recheck the connection verified before preflight so disconnect or reconnect wins ahead of a stale delivery.
        try (var statement = conn.createStatement()) {
            statement.execute("SET LOCAL lock_timeout = '2s'");
            statement.execute("SET LOCAL statement_timeout = '4s'");
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id FROM repositories WHERE id = ? AND disconnected_at IS NULL AND updated_at = ?
                FOR NO KEY UPDATE
                """)) {
            ps.setObject(1, repo.repositoryId());
            ps.setTimestamp(2, Timestamp.from(repo.connectionUpdatedAt()));
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new RepositoryConnectionChanged();
                }
            }
        }
    }

    private static final class RepositoryConnectionChanged extends RuntimeException {}

    private static final class DeliveryConflict extends RuntimeException {}

    private boolean tryRecordSimpleReceipt(
            GitHubRawWebhookVerifier.VerifiedRepository repo, String deliveryId, String payloadSha256,
            String eventName, Instant now)
            throws SQLException {
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                lockRepositoryForWrite(conn, repo);
                UUID repositoryId = repo.repositoryId();
                boolean inserted = insertProcessingReceipt(conn, repositoryId, deliveryId, payloadSha256, eventName, now);
                if (inserted) {
                    completeReceiptAndAttempt(conn, repositoryId, deliveryId, eventName, now);
                }
                conn.commit();
                return inserted;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    /**
     * False when this delivery ID or the same bytes under another ID were stored before. GitHub's "Redeliver" does
     * either, and both count as processed. The repository lock is held, so an earlier receipt is complete.
     */
    private static boolean insertProcessingReceipt(
            Connection conn, UUID repositoryId, String deliveryId, String payloadSha256,
            String eventName, Instant now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO github_webhook_receipts (
                    repository_id, delivery_id, payload_sha256, event_name, status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'PROCESSING', ?, ?)
                ON CONFLICT DO NOTHING
                """)) {
            ps.setObject(1, repositoryId);
            ps.setString(2, deliveryId);
            ps.setString(3, payloadSha256);
            ps.setString(4, eventName);
            ps.setTimestamp(5, Timestamp.from(now));
            ps.setTimestamp(6, Timestamp.from(now));
            if (ps.executeUpdate() > 0) {
                return true;
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT 1 FROM github_webhook_receipts
                WHERE repository_id = ? AND delivery_id = ? AND payload_sha256 <> ?
                """)) {
            ps.setObject(1, repositoryId);
            ps.setString(2, deliveryId);
            ps.setString(3, payloadSha256);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    throw new DeliveryConflict();
                }
            }
        }
        recordAttempt(conn, repositoryId, deliveryId, eventName, "PROCESSED", now);
        return false;
    }

    /** Connection health for the settings page. Best effort: it never changes the answer to GitHub. */
    private void recordFailedAttempt(UUID repositoryId, String deliveryId, String eventName, Instant now) {
        if (!GitHubRawWebhookVerifier.hasValidHeaders(eventName, deliveryId)) {
            return;
        }
        try (Connection conn = gitciDataSource.getConnection()) {
            recordAttempt(conn, repositoryId, deliveryId, eventName, "FAILED", now);
        } catch (SQLException | RuntimeException failed) {
            log.warn("GitHub webhook attempt not recorded exceptionType={}", failed.getClass().getSimpleName());
        }
    }

    /** One row for each delivery, so a retry replaces the earlier result instead of adding a failure. */
    private static void recordAttempt(Connection conn, UUID repositoryId, String deliveryId, String eventName,
            String outcome, Instant now) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO github_webhook_delivery_attempts (
                    repository_id, delivery_id, event_name, outcome, occurred_at
                ) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (repository_id, delivery_id) DO UPDATE SET
                    event_name = EXCLUDED.event_name, outcome = EXCLUDED.outcome, occurred_at = EXCLUDED.occurred_at
                """)) {
            ps.setObject(1, repositoryId);
            ps.setString(2, deliveryId);
            ps.setString(3, eventName);
            ps.setString(4, outcome);
            ps.setTimestamp(5, Timestamp.from(now));
            ps.executeUpdate();
        }
    }

    private static void completeReceiptAndAttempt(
            Connection conn, UUID repositoryId, String deliveryId, String eventName, Instant now)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE github_webhook_receipts
                SET status = 'COMPLETED', completed_at = ?, updated_at = ?
                WHERE repository_id = ? AND delivery_id = ?
                """)) {
            ps.setTimestamp(1, Timestamp.from(now));
            ps.setTimestamp(2, Timestamp.from(now));
            ps.setObject(3, repositoryId);
            ps.setString(4, deliveryId);
            ps.executeUpdate();
        }
        recordAttempt(conn, repositoryId, deliveryId, eventName, "PROCESSED", now);
    }

    private static UUID upsertCommit(
            Connection conn, UUID repositoryId, String sha, String message, String authorName, Instant committedAt)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO git_commits (repository_id, sha, message, author_name, committed_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (repository_id, sha) DO UPDATE SET updated_at = CURRENT_TIMESTAMP
                RETURNING id
                """)) {
            ps.setObject(1, repositoryId);
            ps.setString(2, sha);
            ps.setString(3, message);
            ps.setString(4, (authorName == null || authorName.isBlank()) ? null : authorName.trim());
            ps.setTimestamp(5, Timestamp.from(committedAt));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getObject(1, UUID.class);
            }
        }
    }

    private static boolean insertCommitTaskLink(Connection conn, UUID commitId, UUID taskId, String sourceKind)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO git_commit_task_links (commit_id, task_id, source_kind)
                VALUES (?, ?, ?)
                ON CONFLICT (commit_id, task_id) DO NOTHING
                """)) {
            ps.setObject(1, commitId);
            ps.setObject(2, taskId);
            ps.setString(3, sourceKind);
            return ps.executeUpdate() > 0;
        }
    }

    private static void syncCommitSingleTaskMirror(Connection conn, UUID commitId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE git_commits
                SET task_id = CASE
                    WHEN (SELECT count(*) FROM git_commit_task_links WHERE commit_id = ?) = 1
                    THEN (SELECT task_id FROM git_commit_task_links WHERE commit_id = ? LIMIT 1)
                    ELSE NULL
                END
                WHERE id = ?
                """)) {
            ps.setObject(1, commitId);
            ps.setObject(2, commitId);
            ps.setObject(3, commitId);
            ps.executeUpdate();
        }
    }

    private record PullRequestState(String status, Instant providerUpdatedAt, String headSha) {
        boolean shouldIgnore(String incomingStatus, Instant incomingUpdatedAt) {
            return incomingUpdatedAt == null
                    || ("MERGED".equals(status) && !"MERGED".equals(incomingStatus))
                    || (providerUpdatedAt != null && incomingUpdatedAt.isBefore(providerUpdatedAt));
        }
    }

    private static PullRequestState findExistingPr(Connection conn, UUID repositoryId, int prNumber)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT status, provider_updated_at, head_sha FROM pull_requests
                WHERE repository_id = ? AND pr_number = ? FOR UPDATE
                """)) {
            ps.setObject(1, repositoryId);
            ps.setInt(2, prNumber);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Timestamp providerUpdatedAt = rs.getTimestamp(2);
                return new PullRequestState(rs.getString(1),
                        providerUpdatedAt == null ? null : providerUpdatedAt.toInstant(), rs.getString(3));
            }
        }
    }

    private record PersistedPullRequest(UUID id, String headSha) {
    }

    private static PersistedPullRequest upsertPullRequest(
            Connection conn, UUID repositoryId, int prNumber, String title, String sourceBranch,
            String targetBranch, String status, String prUrl, Instant providerUpdatedAt, String headSha,
            Instant occurredAt)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO pull_requests (
                    repository_id, pr_number, title, source_branch, target_branch,
                    status, pr_url, provider_updated_at, head_sha, head_sha_updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (repository_id, pr_number) DO UPDATE SET
                    title = EXCLUDED.title,
                    source_branch = EXCLUDED.source_branch,
                    target_branch = EXCLUDED.target_branch,
                    status = EXCLUDED.status,
                    pr_url = EXCLUDED.pr_url,
                    provider_updated_at = COALESCE(EXCLUDED.provider_updated_at, pull_requests.provider_updated_at),
                    head_sha = COALESCE(EXCLUDED.head_sha, pull_requests.head_sha),
                    head_sha_updated_at = CASE
                        WHEN EXCLUDED.head_sha IS NULL THEN pull_requests.head_sha_updated_at
                        WHEN pull_requests.head_sha IS DISTINCT FROM EXCLUDED.head_sha THEN EXCLUDED.head_sha_updated_at
                        ELSE COALESCE(pull_requests.head_sha_updated_at, EXCLUDED.head_sha_updated_at)
                    END,
                    updated_at = CURRENT_TIMESTAMP
                RETURNING id, head_sha
                """)) {
            ps.setObject(1, repositoryId);
            ps.setInt(2, prNumber);
            ps.setString(3, title.isBlank() ? "PR #" + prNumber : truncate(title, 255));
            ps.setString(4, sourceBranch.isBlank() ? "unknown" : truncate(sourceBranch, 255));
            ps.setString(5, targetBranch.isBlank() ? "main" : truncate(targetBranch, 255));
            ps.setString(6, status);
            ps.setString(7, truncate(prUrl, 512));
            ps.setTimestamp(8, providerUpdatedAt == null ? null : Timestamp.from(providerUpdatedAt));
            ps.setString(9, headSha);
            ps.setTimestamp(10, headSha == null ? null : Timestamp.from(occurredAt));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return new PersistedPullRequest(rs.getObject(1, UUID.class), rs.getString(2));
            }
        }
    }

    private static void insertPrTaskLink(Connection conn, UUID prId, UUID taskId, String sourceKind)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                INSERT INTO git_pull_request_task_links (pull_request_id, task_id, source_kind)
                VALUES (?, ?, ?)
                ON CONFLICT (pull_request_id, task_id) DO NOTHING
                """)) {
            ps.setObject(1, prId);
            ps.setObject(2, taskId);
            ps.setString(3, sourceKind);
            ps.executeUpdate();
        }
    }

    private static List<UUID> findPullRequestTasks(Connection conn, UUID repositoryId, int prNumber)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id FROM pull_requests WHERE repository_id = ? AND pr_number = ?")) {
            ps.setObject(1, repositoryId);
            ps.setInt(2, prNumber);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? findPullRequestTasks(conn, rs.getObject(1, UUID.class)) : List.of();
            }
        }
    }

    private static List<UUID> findPullRequestTasks(Connection conn, UUID prId) throws SQLException {
        var tasks = new ArrayList<UUID>();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT task_id FROM git_pull_request_task_links WHERE pull_request_id = ? ORDER BY task_id
                """)) {
            ps.setObject(1, prId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tasks.add(rs.getObject(1, UUID.class));
                }
            }
        }
        return tasks;
    }

    private static void syncPrSingleTaskMirror(Connection conn, UUID prId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("""
                UPDATE pull_requests
                SET task_id = CASE
                    WHEN (SELECT count(*) FROM git_pull_request_task_links WHERE pull_request_id = ?) = 1
                    THEN (SELECT task_id FROM git_pull_request_task_links WHERE pull_request_id = ? LIMIT 1)
                    ELSE NULL
                END
                WHERE id = ?
                """)) {
            ps.setObject(1, prId);
            ps.setObject(2, prId);
            ps.setObject(3, prId);
            ps.executeUpdate();
        }
    }

    public static List<String> parseTaskKeys(String input) {
        if (input == null || input.isBlank()) {
            return List.of();
        }
        if (input.getBytes(StandardCharsets.UTF_8).length > 65_536) {
            return List.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        Matcher m = TASK_REF.matcher(input);
        while (m.find() && keys.size() < 20) {
            int num = Integer.parseInt(m.group(1));
            if (num == 0) {
                continue;
            }
            keys.add("T-" + (num < 100 ? (num < 10 ? "00" : "0") : "") + num);
        }
        return List.copyOf(keys);
    }

    private static String mapConclusion(String conclusion) {
        return switch (conclusion) {
            case "failure" -> "FAILED";
            case "success" -> "SUCCESS";
            case "cancelled" -> "CANCELLED";
            case "skipped" -> "SKIPPED";
            case "timed_out" -> "TIMED_OUT";
            case "action_required" -> "ACTION_REQUIRED";
            case "neutral" -> "NEUTRAL";
            case "stale" -> "STALE";
            default -> "UNKNOWN";
        };
    }

    private static Instant parseInstant(String raw, Instant fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static String limitBytes(String value, int max) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= max) return value;
        int end = max;
        while ((bytes[end] & 0xC0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
