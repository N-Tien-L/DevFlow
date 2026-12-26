package io.devflow.split.gitci;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.transport.BrokerPublishStatus;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * T-085 D5 Task 7.2: Upgrades BOTH existing GitCI outboxes ({@code git_domain_event_outbox} and
 * {@code ci_failure_event_outbox}) plus durable per-task {@code split_ci_task_failed_intents}
 * to relay through {@link RabbitMqSplitBroker} with durable per-destination delivery confirms.
 *
 * <p>Retains leases ({@code claim_token}/{@code lease_until}) on the existing outbox tables and
 * marks a parent row {@code PUBLISHED} ONLY after every required destination in
 * {@code split_transport_deliveries} is positively confirmed with zero unroutable returns.
 */
public final class GitCiOutboxRelayWorker {

    private static final Duration LEASE_DURATION = Duration.ofSeconds(30);
    private static final int MAX_ATTEMPTS = 5;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final DataSource gitciDataSource;
    private final RabbitMqSplitBroker broker;
    private final String workerId = UUID.randomUUID().toString();

    public GitCiOutboxRelayWorker(DataSource gitciDataSource, RabbitMqSplitBroker broker) {
        this.gitciDataSource = gitciDataSource;
        this.broker = broker;
    }

    private enum SourceTable {
        GIT_DOMAIN_OUTBOX,
        CI_FAILURE_OUTBOX,
        CI_TASK_FAILED_INTENT
    }

    private record ClaimedGitCiDelivery(
            UUID deliveryId,
            SourceTable sourceTable,
            UUID parentId,
            UUID claimToken,
            int attemptCount,
            Instant leaseExpiresAt,
            SplitEventEnvelope envelope) {
    }

    /**
     * Claims and relays up to {@code maxCount} pending deliveries across all three GitCI sources.
     *
     * @return number of deliveries attempted.
     */
    public int relayPending(Instant now, int maxCount) throws SQLException {
        int relayed = 0;
        while (relayed < maxCount && relayOne(now)) {
            relayed++;
        }
        return relayed;
    }

    public boolean relayOne(Instant now) throws SQLException {
        ClaimedGitCiDelivery claim = claimNextDelivery(now);
        if (claim == null) {
            return false;
        }
        BrokerPublishStatus status = broker.publishMandatory(claim.envelope());
        if (status == BrokerPublishStatus.CONFIRMED) {
            markConfirmed(claim, now);
        } else {
            boolean terminal = status == BrokerPublishStatus.ACL_DENIED || claim.attemptCount() >= MAX_ATTEMPTS;
            Instant retryAt = terminal ? null : now.plusSeconds(1L << (claim.attemptCount() - 1));
            recordFailure(claim, status.name(), now, retryAt);
        }
        return true;
    }

    private ClaimedGitCiDelivery claimNextDelivery(Instant now) throws SQLException {
        UUID claimToken = UUID.randomUUID();
        Instant leaseExpiresAt = now.plus(LEASE_DURATION);
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Claim next pending delivery row from split_transport_deliveries
                UUID deliveryId = null;
                UUID eventId = null;
                String destination = null;
                long sequenceNumber = 0;
                int nextAttempt = 0;

                try (PreparedStatement ps = conn.prepareStatement("""
                        SELECT id, event_id, destination, sequence_number, attempt_count
                        FROM split_transport_deliveries
                        WHERE status = 'PENDING'
                          AND (lease_expires_at IS NULL OR lease_expires_at <= ?)
                        ORDER BY created_at ASC, sequence_number ASC
                        FOR UPDATE SKIP LOCKED
                        LIMIT 1
                        """)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            deliveryId = rs.getObject(1, UUID.class);
                            eventId = rs.getObject(2, UUID.class);
                            destination = rs.getString(3);
                            sequenceNumber = rs.getLong(4);
                            nextAttempt = rs.getInt(5) + 1;
                        }
                    }
                }

                if (deliveryId == null) {
                    conn.commit();
                    return null;
                }

                // Resolve parent row across git_domain_event_outbox, ci_failure_event_outbox, split_ci_task_failed_intents
                ClaimedGitCiDelivery resolved = resolveAndLeaseParent(
                        conn, deliveryId, eventId, destination, sequenceNumber, nextAttempt, claimToken, leaseExpiresAt);
                if (resolved == null) {
                    conn.rollback();
                    return null;
                }

                try (PreparedStatement upd = conn.prepareStatement("""
                        UPDATE split_transport_deliveries
                        SET lease_owner = ?, lease_expires_at = ?, attempt_count = ?
                        WHERE id = ?
                        """)) {
                    upd.setString(1, workerId);
                    upd.setTimestamp(2, Timestamp.from(leaseExpiresAt));
                    upd.setInt(3, nextAttempt);
                    upd.setObject(4, deliveryId);
                    upd.executeUpdate();
                }

                conn.commit();
                return resolved;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private ClaimedGitCiDelivery resolveAndLeaseParent(
            Connection conn,
            UUID deliveryId,
            UUID eventId,
            String destination,
            long sequenceNumber,
            int attemptCount,
            UUID claimToken,
            Instant leaseExpiresAt) throws SQLException {
        // 1. Check git_domain_event_outbox
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, repository_id, task_id, event_type, git_object_key, repo, pr_url,
                       author, occurred_at, workspace_id, actor_github_id
                FROM git_domain_event_outbox
                WHERE id = ?
                FOR UPDATE
                """)) {
            ps.setObject(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    UUID repositoryId = rs.getObject(2, UUID.class);
                    UUID taskId = rs.getObject(3, UUID.class);
                    String eventType = rs.getString(4);
                    String gitObjectKey = rs.getString(5);
                    String repo = rs.getString(6);
                    String prUrl = rs.getString(7);
                    String author = rs.getString(8);
                    Instant occurredAt = rs.getTimestamp(9).toInstant();
                    UUID workspaceId = rs.getObject(10, UUID.class);
                    long actorGh = rs.getLong(11);
                    Long actorGithubId = rs.wasNull() ? null : actorGh;

                    try (PreparedStatement upd = conn.prepareStatement("""
                            UPDATE git_domain_event_outbox
                            SET status = 'PROCESSING', claim_token = ?, lease_until = ?, attempts = attempts + 1
                            WHERE id = ?
                            """)) {
                        upd.setObject(1, claimToken);
                        upd.setTimestamp(2, Timestamp.from(leaseExpiresAt));
                        upd.setObject(3, eventId);
                        upd.executeUpdate();
                    }

                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("taskId", taskId.toString());
                    payload.put("repositoryId", repositoryId.toString());
                    payload.put("repo", repo);
                    payload.put("gitObjectKey", gitObjectKey);
                    if (prUrl != null) {
                        payload.put("prUrl", prUrl);
                    }
                    if (author != null) {
                        payload.put("author", author);
                    }
                    if (actorGithubId != null) {
                        payload.put("actorGithubId", actorGithubId);
                    }

                    SplitEventEnvelope env = new SplitEventEnvelope(
                            eventId, eventType, SplitEventEnvelope.CURRENT_SCHEMA_VERSION,
                            occurredAt, eventId, eventId, workspaceId, taskId,
                            "gitci", destination, sequenceNumber, toJson(payload));
                    return new ClaimedGitCiDelivery(
                            deliveryId, SourceTable.GIT_DOMAIN_OUTBOX, eventId, claimToken, attemptCount, leaseExpiresAt, env);
                }
            }
        }

        // 2. Check ci_failure_event_outbox
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT id, pipeline_id, failure_id, repository_id, workspace_id,
                       provider_run_id, run_attempt, repo, commit_sha, occurred_at
                FROM ci_failure_event_outbox
                WHERE id = ?
                FOR UPDATE
                """)) {
            ps.setObject(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    UUID pipelineId = rs.getObject(2, UUID.class);
                    UUID failureId = rs.getObject(3, UUID.class);
                    UUID repositoryId = rs.getObject(4, UUID.class);
                    UUID workspaceId = rs.getObject(5, UUID.class);
                    String providerRunId = rs.getString(6);
                    int runAttempt = rs.getInt(7);
                    String repo = rs.getString(8);
                    String commitSha = rs.getString(9);
                    Instant occurredAt = rs.getTimestamp(10).toInstant();

                    try (PreparedStatement upd = conn.prepareStatement("""
                            UPDATE ci_failure_event_outbox
                            SET status = 'PROCESSING', claim_token = ?, lease_until = ?, attempts = LEAST(attempts + 1, 8)
                            WHERE id = ?
                            """)) {
                        upd.setObject(1, claimToken);
                        upd.setTimestamp(2, Timestamp.from(leaseExpiresAt));
                        upd.setObject(3, eventId);
                        upd.executeUpdate();
                    }

                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("pipelineId", pipelineId.toString());
                    payload.put("failureId", failureId.toString());
                    payload.put("repositoryId", repositoryId.toString());
                    payload.put("providerRunId", providerRunId);
                    payload.put("runAttempt", runAttempt);
                    payload.put("repo", repo);
                    payload.put("commitSha", commitSha);
                    payload.put("rawLogReference", "ci-log:" + failureId);

                    SplitEventEnvelope env = new SplitEventEnvelope(
                            eventId, "ci.failure_detected", SplitEventEnvelope.CURRENT_SCHEMA_VERSION,
                            occurredAt, eventId, pipelineId, workspaceId, pipelineId,
                            "gitci", destination, sequenceNumber, toJson(payload));
                    return new ClaimedGitCiDelivery(
                            deliveryId, SourceTable.CI_FAILURE_OUTBOX, eventId, claimToken, attemptCount, leaseExpiresAt, env);
                }
            }
        }

        // 3. Check split_ci_task_failed_intents
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT event_id, pipeline_id, task_id, repository_id, workspace_id,
                       provider_run_id, run_attempt, repo, commit_sha, correlation_id, causation_id, occurred_at
                FROM split_ci_task_failed_intents
                WHERE event_id = ?
                FOR UPDATE
                """)) {
            ps.setObject(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    UUID pipelineId = rs.getObject(2, UUID.class);
                    UUID taskId = rs.getObject(3, UUID.class);
                    UUID repositoryId = rs.getObject(4, UUID.class);
                    UUID workspaceId = rs.getObject(5, UUID.class);
                    String providerRunId = rs.getString(6);
                    int runAttempt = rs.getInt(7);
                    String repo = rs.getString(8);
                    String commitSha = rs.getString(9);
                    UUID correlationId = rs.getObject(10, UUID.class);
                    UUID causationId = rs.getObject(11, UUID.class);
                    Instant occurredAt = rs.getTimestamp(12).toInstant();

                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("pipelineId", pipelineId.toString());
                    payload.put("taskId", taskId.toString());
                    payload.put("repositoryId", repositoryId.toString());
                    payload.put("providerRunId", providerRunId);
                    payload.put("runAttempt", runAttempt);
                    payload.put("repo", repo);
                    payload.put("commitSha", commitSha);

                    SplitEventEnvelope env = new SplitEventEnvelope(
                            eventId, "ci.task_failed", SplitEventEnvelope.CURRENT_SCHEMA_VERSION,
                            occurredAt, correlationId, causationId, workspaceId, taskId,
                            "gitci", destination, sequenceNumber, toJson(payload));
                    return new ClaimedGitCiDelivery(
                            deliveryId, SourceTable.CI_TASK_FAILED_INTENT, eventId, claimToken, attemptCount, leaseExpiresAt, env);
                }
            }
        }
        return null;
    }

    private void markConfirmed(ClaimedGitCiDelivery claim, Instant now) throws SQLException {
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE split_transport_deliveries
                        SET status = 'CONFIRMED', confirmed_at = ?, lease_owner = NULL, lease_expires_at = NULL, last_error = NULL
                        WHERE id = ? AND status = 'PENDING' AND lease_owner = ? AND attempt_count = ?
                        """)) {
                    ps.setTimestamp(1, Timestamp.from(now));
                    ps.setObject(2, claim.deliveryId());
                    ps.setString(3, workerId);
                    ps.setInt(4, claim.attemptCount());
                    if (ps.executeUpdate() == 0) {
                        conn.rollback();
                        return;
                    }
                }

                refreshParentStatus(conn, claim, now);
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private void recordFailure(ClaimedGitCiDelivery claim, String reason, Instant now, Instant retryAt)
            throws SQLException {
        try (Connection conn = gitciDataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE split_transport_deliveries
                        SET status = ?, last_error = ?, lease_owner = NULL, lease_expires_at = ?
                        WHERE id = ? AND status = 'PENDING' AND lease_owner = ? AND attempt_count = ?
                        """)) {
                    ps.setString(1, retryAt == null ? "QUARANTINED" : "PENDING");
                    ps.setString(2, reason);
                    ps.setTimestamp(3, retryAt == null ? null : Timestamp.from(retryAt));
                    ps.setObject(4, claim.deliveryId());
                    ps.setString(5, workerId);
                    ps.setInt(6, claim.attemptCount());
                    if (ps.executeUpdate() == 0) {
                        conn.rollback();
                        return;
                    }
                }
                refreshParentStatus(conn, claim, now);
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    private static void refreshParentStatus(Connection conn, ClaimedGitCiDelivery claim, Instant now)
            throws SQLException {
        String lockSql = switch (claim.sourceTable()) {
            case GIT_DOMAIN_OUTBOX -> "SELECT id FROM git_domain_event_outbox WHERE id = ? FOR UPDATE";
            case CI_FAILURE_OUTBOX -> "SELECT id FROM ci_failure_event_outbox WHERE id = ? FOR UPDATE";
            case CI_TASK_FAILED_INTENT -> "SELECT event_id FROM split_ci_task_failed_intents WHERE event_id = ? FOR UPDATE";
        };
        // Follow claimNextDelivery's lock order: delivery first, then parent.
        try (PreparedStatement ps = conn.prepareStatement(lockSql)) {
            ps.setObject(1, claim.parentId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return;
                }
            }
        }

        // Read in a separate statement so concurrent confirms committed while waiting for the lock are visible.
        String targetStatus;
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT CASE
                    WHEN bool_or(status = 'QUARANTINED') THEN 'FAILED'
                    WHEN bool_and(status = 'CONFIRMED') THEN 'PUBLISHED'
                    ELSE 'PENDING'
                END
                FROM split_transport_deliveries WHERE event_id = ?
                """)) {
            ps.setObject(1, claim.parentId());
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                targetStatus = rs.getString(1);
            }
        }
        updateParentStatus(conn, claim, targetStatus, now);
    }

    private static void updateParentStatus(Connection conn, ClaimedGitCiDelivery claim, String targetStatus, Instant now)
            throws SQLException {
        boolean published = "PUBLISHED".equals(targetStatus);
        switch (claim.sourceTable()) {
            case GIT_DOMAIN_OUTBOX -> {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE git_domain_event_outbox
                        SET status = ?, claim_token = NULL, lease_until = NULL, published_at = ?
                        WHERE id = ?
                        """)) {
                    ps.setString(1, targetStatus);
                    ps.setTimestamp(2, published ? Timestamp.from(now) : null);
                    ps.setObject(3, claim.parentId());
                    ps.executeUpdate();
                }
            }
            case CI_FAILURE_OUTBOX -> {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE ci_failure_event_outbox
                        SET status = ?, claim_token = NULL, lease_until = NULL, published_at = ?
                        WHERE id = ?
                        """)) {
                    ps.setString(1, targetStatus);
                    ps.setTimestamp(2, published ? Timestamp.from(now) : null);
                    ps.setObject(3, claim.parentId());
                    ps.executeUpdate();
                }
            }
            case CI_TASK_FAILED_INTENT -> {
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE split_ci_task_failed_intents
                        SET status = ?, published_at = ?
                        WHERE event_id = ?
                        """)) {
                    ps.setString(1, targetStatus);
                    ps.setTimestamp(2, published ? Timestamp.from(now) : null);
                    ps.setObject(3, claim.parentId());
                    ps.executeUpdate();
                }
            }
        }
    }

    private static String toJson(Map<String, Object> map) {
        try {
            return MAPPER.writeValueAsString(map);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize GitCI event payload", ex);
        }
    }
}
