package io.devflow.gitci.internal;

import io.devflow.common.event.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable, at-least-once transport for the three Git business events. No payload text is logged. */
@Component
public class GitDomainEventOutbox implements GitOutboxRequeue {
    private static final Logger log = LoggerFactory.getLogger(GitDomainEventOutbox.class);
    static final int DEFAULT_BATCH_SIZE = 10;
    static final int MAX_BATCH_SIZE = 50;
    static final int DEFAULT_LEASE_SECONDS = 120;
    static final int PER_EVENT_BUDGET_SECONDS = 6;
    static final int DEFAULT_PUBLISHED_RETENTION_DAYS = 7;
    static final int DEFAULT_FAILED_ALERT_AFTER_DAYS = 1;
    static final int DEFAULT_FAILED_RETENTION_DAYS = 30;
    private static final int MAX_ATTEMPTS = 8;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final ApplicationEventPublisher publisher;
    private final MeterRegistry metrics;
    private final GitActorResolver actors;
    private final WorkspaceWriteFence writeFence;
    private final TransactionTemplate transactions;
    private final TransactionTemplate outsideTransaction;
    private final boolean workerEnabled;
    private final int batchSize;
    private final int leaseSeconds;
    private final int publishedRetentionDays;
    private final int failedAlertAfterDays;
    private final int failedRetentionDays;
    /** Longer than any outbox lives. */
    private static final int KEPT_DAYS = 36_500;

    public record Entry(UUID id, UUID taskId, String type, String key, String repo, String url,
                        String author, Instant occurredAt, UUID token, int attempts, UUID repositoryId, UUID workspaceId,
                        Long actorGithubId) {
        /** The sender id stays on the row; events only ever receive the resolved DevFlow user id (or null). */
        DevFlowEvent event(UUID actorId) {
            return switch (type) {
                case EventTypes.GIT_COMMIT_LINKED -> new GitCommitLinkedEvent(taskId, key, repo, author, occurredAt, id, repositoryId, workspaceId);
                case EventTypes.GIT_PR_OPENED -> new GitPrOpenedEvent(taskId, url, repo, actorId, occurredAt, id, repositoryId, workspaceId);
                case EventTypes.GIT_PR_MERGED -> new GitPrMergedEvent(taskId, url, repo, actorId, occurredAt, id, repositoryId, workspaceId);
                default -> throw new IllegalStateException("Unsupported Git event type");
            };
        }
    }

    public record CleanupSummary(int publishedPurged, int failedAlerted, int failedPurged) { }

    /** Without an actor resolver every PR event is published with a null actor, as before T-049. */
    public GitDomainEventOutbox(JdbcTemplate jdbc, PlatformTransactionManager manager,
            ApplicationEventPublisher publisher, MeterRegistry metrics, boolean workerEnabled) {
        this(jdbc, manager, publisher, metrics, null, workerEnabled,
                DEFAULT_BATCH_SIZE, DEFAULT_LEASE_SECONDS,
                DEFAULT_PUBLISHED_RETENTION_DAYS, DEFAULT_FAILED_ALERT_AFTER_DAYS, DEFAULT_FAILED_RETENTION_DAYS,
                WorkspaceWriteFence.legacyBackwardCompatible());
    }

    GitDomainEventOutbox(JdbcTemplate jdbc, PlatformTransactionManager manager,
            ApplicationEventPublisher publisher, MeterRegistry metrics, GitActorResolver actors,
            boolean workerEnabled, int batchSize, int leaseSeconds,
            int publishedRetentionDays, int failedAlertAfterDays, int failedRetentionDays) {
        this(jdbc, manager, publisher, metrics, actors, workerEnabled, batchSize, leaseSeconds,
                publishedRetentionDays, failedAlertAfterDays, failedRetentionDays,
                WorkspaceWriteFence.legacyBackwardCompatible());
    }

    @Autowired
    GitDomainEventOutbox(JdbcTemplate jdbc, PlatformTransactionManager manager,
            ApplicationEventPublisher publisher, MeterRegistry metrics, GitActorResolver actors,
            @Value("${devflow.gitci.outbox.worker-enabled:true}") boolean workerEnabled,
            @Value("${devflow.gitci.outbox.batch-size:10}") int batchSize,
            @Value("${devflow.gitci.outbox.lease-seconds:120}") int leaseSeconds,
            @Value("${devflow.gitci.outbox.published-retention-days:7}") int publishedRetentionDays,
            @Value("${devflow.gitci.outbox.failed-alert-after-days:1}") int failedAlertAfterDays,
            @Value("${devflow.gitci.outbox.failed-retention-days:30}") int failedRetentionDays,
            WorkspaceWriteFence writeFence) {
        validateConfiguration(batchSize, leaseSeconds, publishedRetentionDays, failedAlertAfterDays, failedRetentionDays);
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.publisher = publisher;
        this.metrics = metrics;
        this.actors = actors;
        this.writeFence = writeFence;
        this.workerEnabled = workerEnabled;
        this.batchSize = batchSize;
        this.leaseSeconds = leaseSeconds;
        this.publishedRetentionDays = publishedRetentionDays;
        this.failedAlertAfterDays = failedAlertAfterDays;
        this.failedRetentionDays = failedRetentionDays;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transactions.setTimeout(6);
        outsideTransaction = new TransactionTemplate(manager);
        outsideTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        for (String state : List.of("PENDING", "PROCESSING", "FAILED")) {
            metrics.gauge("devflow.gitci.outbox.depth", List.of(io.micrometer.core.instrument.Tag.of("status", state)),
                    this, queue -> queue.depth(state));
        }
        metrics.gauge("devflow.gitci.outbox.oldest.pending.seconds", this, GitDomainEventOutbox::oldestPendingSeconds);
        metrics.gauge("devflow.gitci.outbox.failed.aged", this, GitDomainEventOutbox::agedFailedDepth);
    }

    static void validateConfiguration(
            int batchSize, int leaseSeconds,
            int publishedRetentionDays, int failedAlertAfterDays, int failedRetentionDays) {
        if (batchSize < 1 || batchSize > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Git outbox batchSize must be between 1 and " + MAX_BATCH_SIZE);
        }
        long minLease = (long) batchSize * PER_EVENT_BUDGET_SECONDS;
        if (leaseSeconds < minLease) {
            throw new IllegalArgumentException(
                    "Git outbox leaseSeconds (" + leaseSeconds + ") must be >= batchSize * "
                            + PER_EVENT_BUDGET_SECONDS + "s (" + minLease + "s) to prevent batch lease starvation");
        }
        if (publishedRetentionDays < 1) {
            throw new IllegalArgumentException("Git outbox publishedRetentionDays must be >= 1");
        }
        if (failedAlertAfterDays < 1) {
            throw new IllegalArgumentException("Git outbox failedAlertAfterDays must be >= 1");
        }
        if (failedRetentionDays <= failedAlertAfterDays) {
            throw new IllegalArgumentException(
                    "Git outbox failedRetentionDays (" + failedRetentionDays
                            + ") must be strictly greater than failedAlertAfterDays (" + failedAlertAfterDays
                            + ") so alerts always fire before purging FAILED rows");
        }
    }

    int batchSize() { return batchSize; }
    int leaseSeconds() { return leaseSeconds; }

    record Pending(UUID repository, UUID task, String type, String key, String repo,
                   String url, String author, Instant occurredAt, Long actorGithubId) { }

    /** Must join the webhook transaction; metrics count committed inserts only. */
    void enqueue(List<Pending> pending) {
        if (pending.isEmpty()) return;
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("Git outbox requires a transaction");
        writeFence.requireAll(workspaceIdsForRepositories(pending.stream().map(Pending::repository).toList()));
        int[][] counts = jdbc.batchUpdate("""
                INSERT INTO git_domain_event_outbox(id,repository_id,task_id,event_type,git_object_key,repo,pr_url,author,occurred_at,actor_github_id,workspace_id)
                SELECT ?,?,?,?,?,?,?,?,?,?,workspace_id FROM repositories WHERE id=? ON CONFLICT(repository_id,event_type,git_object_key,task_id) DO NOTHING
                """, pending, 200, (ps, row) -> {
            ps.setObject(1, UUID.randomUUID()); ps.setObject(2, row.repository()); ps.setObject(3, row.task());
            ps.setString(4, row.type()); ps.setString(5, row.key()); ps.setString(6, row.repo());
            ps.setString(7, row.url()); ps.setString(8, row.author()); ps.setTimestamp(9, Timestamp.from(row.occurredAt())); ps.setObject(10, row.actorGithubId(), java.sql.Types.BIGINT); ps.setObject(11, row.repository());
        });
        var inserted = new java.util.HashMap<String, Integer>();
        int index = 0;
        for (int[] batch : counts) for (int count : batch) {
            if (count > 0 || count == java.sql.Statement.SUCCESS_NO_INFO)
                inserted.merge(pending.get(index).type(), 1, Integer::sum);
            index++;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                inserted.forEach((type, count) -> metric(type, "enqueued", count));
            }
        });
    }

    private List<UUID> workspaceIdsForRepositories(List<UUID> repositoryIds) {
        var ids = repositoryIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return List.of();
        return namedJdbc.queryForList("""
                SELECT DISTINCT workspace_id FROM repositories WHERE id IN (:ids) ORDER BY workspace_id
                """, new MapSqlParameterSource("ids", ids), UUID.class);
    }

    @Scheduled(fixedDelayString = "${devflow.gitci.outbox.poll-interval-ms:1000}")
    void poll() {
        if (!workerEnabled) return;
        try { dispatch(); }
        catch (RuntimeException ex) {
            metrics.counter("devflow.gitci.outbox.worker.errors").increment();
            log.warn("Git outbox worker failed; durable rows remain recoverable");
        }
    }

    /** Also usable by internal operational tooling/tests while scheduled polling is paused. */
    public void dispatch() {
        outsideTransaction.executeWithoutResult(ignored -> {
            var cache = new GitActorResolver.Cache();
            for (Entry entry : claim()) publish(entry, cache);
        });
    }

    public List<Entry> claim() {
        return transactions.execute(ignored -> {
            var workspaces = jdbc.queryForList("""
                    SELECT DISTINCT workspace_id FROM git_domain_event_outbox
                    WHERE (attempts>=8 AND ((status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP) OR status='PENDING'))
                       OR (attempts<8 AND ((status='PENDING' AND next_attempt_at<=CURRENT_TIMESTAMP)
                            OR (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP)))
                    ORDER BY workspace_id
                    """, UUID.class);
            if (workspaces.isEmpty()) return List.<Entry>of();
            writeFence.requireAll(workspaces);
            jdbc.execute("SET LOCAL lock_timeout = '2s'");
            jdbc.execute("SET LOCAL statement_timeout = '4s'");
            var exhausted = jdbc.queryForList("""
                    UPDATE git_domain_event_outbox SET status='FAILED',claim_token=NULL,lease_until=NULL
                    WHERE id IN (SELECT id FROM git_domain_event_outbox WHERE attempts>=8
                        AND ((status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP) OR status='PENDING')
                        LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING event_type
                    """, String.class, MAX_BATCH_SIZE);
            exhausted.forEach(type -> { metric(type, "failed", 1); log.warn("Git outbox exhausted retry budget type={}", type); });
            return jdbc.query("""
                    UPDATE git_domain_event_outbox o SET status='PROCESSING',claim_token=?,
                        lease_until=CURRENT_TIMESTAMP + (? * INTERVAL '1 second'),attempts=attempts+1
                    WHERE id IN (SELECT id FROM git_domain_event_outbox WHERE attempts<8 AND
                        ((status='PENDING' AND next_attempt_at<=CURRENT_TIMESTAMP) OR
                         (status='PROCESSING' AND lease_until<=CURRENT_TIMESTAMP))
                        ORDER BY created_at,id LIMIT ? FOR UPDATE SKIP LOCKED)
                    RETURNING o.*
                    """, (rs, n) -> new Entry(rs.getObject("id", UUID.class), rs.getObject("task_id", UUID.class),
                    rs.getString("event_type"), rs.getString("git_object_key"), rs.getString("repo"), rs.getString("pr_url"),
                    rs.getString("author"), rs.getTimestamp("occurred_at").toInstant(), rs.getObject("claim_token", UUID.class),
                    rs.getInt("attempts"), rs.getObject("repository_id", UUID.class), rs.getObject("workspace_id", UUID.class),
                    (Long) rs.getObject("actor_github_id")), UUID.randomUUID(), leaseSeconds, batchSize);
        });
    }

    public void publish(Entry entry) { publish(entry, new GitActorResolver.Cache()); }

    private void publish(Entry entry, GitActorResolver.Cache cache) {
        outsideTransaction.executeWithoutResult(ignored -> publishOutsideTransaction(entry, cache));
    }

    private void publishOutsideTransaction(Entry entry, GitActorResolver.Cache cache) {
        Boolean prepared = transactions.execute(ignored -> {
            writeFence.require(entry.workspaceId());
            Integer owned = jdbc.queryForObject("""
                    SELECT count(*) FROM git_domain_event_outbox WHERE id=? AND status='PROCESSING'
                        AND claim_token=? AND lease_until>CURRENT_TIMESTAMP
                        AND EXISTS (SELECT 1 FROM repositories r WHERE r.id=repository_id AND r.workspace_id=git_domain_event_outbox.workspace_id)
                    """, Integer.class, entry.id(), entry.token());
            if (owned == null || owned == 0) return false; // Deleted, expired or reclaimed; do not publish stale claims.
            int renewed = jdbc.update("""
                    UPDATE git_domain_event_outbox SET lease_until=CURRENT_TIMESTAMP + (? * INTERVAL '1 second')
                    WHERE status='PROCESSING' AND claim_token=? AND lease_until>CURRENT_TIMESTAMP
                    """, leaseSeconds, entry.token());
            return renewed > 0; // Lease expired before renewal; do not publish stale claims.
        });
        if (!Boolean.TRUE.equals(prepared)) return;
        long start = System.nanoTime();
        try {
            // Resolved here, outside any transaction and after the lease check; it never throws and never blocks the event.
            publisher.publishEvent(entry.event(actors == null ? null
                    : actors.resolve(entry.type(), entry.actorGithubId(), entry.workspaceId(), cache)));
            Boolean published = transactions.execute(ignored -> {
                writeFence.require(entry.workspaceId());
                return jdbc.update("""
                        UPDATE git_domain_event_outbox SET status='PUBLISHED',published_at=CURRENT_TIMESTAMP,
                            claim_token=NULL,lease_until=NULL WHERE id=? AND status='PROCESSING' AND claim_token=?
                        """, entry.id(), entry.token()) == 1;
            });
            if (Boolean.TRUE.equals(published)) metric(entry.type(), "published", 1);
        } catch (RuntimeException ex) {
            boolean failed = entry.attempts() >= MAX_ATTEMPTS;
            long delay = ThreadLocalRandom.current().nextLong(backoffSeconds(entry.attempts()), backoffSeconds(entry.attempts()) * 2 + 1);
            Integer changed = transactions.execute(ignored -> {
                writeFence.require(entry.workspaceId());
                return jdbc.update("""
                        UPDATE git_domain_event_outbox SET status=?,next_attempt_at=CURRENT_TIMESTAMP + (? * INTERVAL '1 second'),
                            claim_token=NULL,lease_until=NULL WHERE id=? AND status='PROCESSING' AND claim_token=?
                        """, failed ? "FAILED" : "PENDING", delay, entry.id(), entry.token());
            });
            if (changed != null && changed == 1) {
                metric(entry.type(), failed ? "failed" : "retry", 1);
                log.warn("Git outbox delivery deferred id={} type={} attempts={} failed={}", entry.id(), entry.type(), entry.attempts(), failed);
            }
        } finally {
            metrics.timer("devflow.gitci.outbox.publish.duration", "type", entry.type())
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    static long backoffSeconds(int attempts) { return Math.min(300, 1L << Math.min(8, Math.max(0, attempts - 1))); }

    /** Internal operational requeue preserving the immutable event snapshot. */
    public boolean requeue(UUID id) {
        return Boolean.TRUE.equals(transactions.execute(ignored -> {
            var workspaces = jdbc.queryForList(
                    "SELECT DISTINCT workspace_id FROM git_domain_event_outbox WHERE id=? AND status='FAILED'",
                    UUID.class, id);
            if (workspaces.isEmpty()) return false;
            writeFence.requireAll(workspaces);
            List<String> types = jdbc.queryForList("""
                    UPDATE git_domain_event_outbox
                    SET status='PENDING',attempts=0,next_attempt_at=CURRENT_TIMESTAMP,claim_token=NULL,lease_until=NULL
                    WHERE id=? AND status='FAILED'
                    RETURNING event_type
                    """, String.class, id);
            types.forEach(type -> metric(type, "requeued", 1));
            return !types.isEmpty();
        }));
    }

    /** Workspace-scoped single-event requeue used by the audited admin/ops API (T-047). */
    @Override
    public boolean requeueInWorkspace(UUID workspaceId, UUID eventId) {
        writeFence.require(workspaceId);
        List<String> types = jdbc.queryForList("""
                UPDATE git_domain_event_outbox
                SET status='PENDING',attempts=0,next_attempt_at=CURRENT_TIMESTAMP,claim_token=NULL,lease_until=NULL
                WHERE id=? AND workspace_id=? AND status='FAILED'
                RETURNING event_type
                """, String.class, eventId, workspaceId);
        types.forEach(type -> metric(type, "requeued", 1));
        return !types.isEmpty();
    }

    /** Workspace-scoped filtered bulk requeue with bounded batch size and SKIP LOCKED (T-047). */
    @Override
    public List<UUID> requeueFilteredInWorkspace(UUID workspaceId, UUID repositoryId, String eventType, int limit) {
        writeFence.require(workspaceId);
        StringBuilder where = new StringBuilder("workspace_id = :workspaceId AND status = 'FAILED'");
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("workspaceId", workspaceId)
                .addValue("limit", limit);
        if (repositoryId != null) {
            where.append(" AND repository_id = :repositoryId");
            params.addValue("repositoryId", repositoryId);
        }
        if (eventType != null) {
            where.append(" AND event_type = :eventType");
            params.addValue("eventType", eventType);
        }
        String sql = "UPDATE git_domain_event_outbox "
                + "SET status='PENDING',attempts=0,next_attempt_at=CURRENT_TIMESTAMP,claim_token=NULL,lease_until=NULL "
                + "WHERE id IN (SELECT id FROM git_domain_event_outbox WHERE " + where
                + " ORDER BY created_at ASC, id ASC LIMIT :limit FOR UPDATE SKIP LOCKED) "
                + "RETURNING id, event_type";
        List<Map<String, Object>> rows = namedJdbc.queryForList(sql, params);
        List<UUID> ids = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            ids.add((UUID) row.get("id"));
            metric(String.valueOf(row.get("event_type")), "requeued", 1);
        }
        return ids;
    }

    @Scheduled(cron = "${devflow.gitci.outbox.cleanup-cron:0 15 4 * * *}", zone = "UTC")
    public void clean() {
        cleanWithSummary();
    }

    /**
     * Executes bounded outbox retention:
     * 1) Purges PUBLISHED rows older than {@code publishedRetentionDays}.
     * 2) Alerts on FAILED rows older than {@code failedAlertAfterDays} BEFORE deletion.
     * 3) Purges FAILED rows older than {@code failedRetentionDays}.
     */
    public CleanupSummary cleanWithSummary() {
        return java.util.Objects.requireNonNull(transactions.execute(ignored -> cleanWithSummaryInTransaction(true)));
    }

    /**
     * Like {@link #clean()}, but FAILED rows stay and raise the alert until somebody requeues them. In the split stack
     * consumers wait for the sequence number of a failed event, and every later event of its task waits behind it.
     */
    void cleanPublished() {
        transactions.executeWithoutResult(ignored -> cleanWithSummaryInTransaction(false));
    }

    private CleanupSummary cleanWithSummaryInTransaction(boolean purgeFailed) {
        var workspaces = jdbc.queryForList("""
                SELECT DISTINCT workspace_id FROM git_domain_event_outbox
                WHERE (status='PUBLISHED' AND published_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 day'))
                   OR (status='FAILED' AND created_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 day'))
                ORDER BY workspace_id
                """, UUID.class, publishedRetentionDays, failedRetentionDays);
        if (!workspaces.isEmpty()) {
            writeFence.requireAll(workspaces);
        }
        int publishedPurged = jdbc.update("""
                DELETE FROM git_domain_event_outbox WHERE id IN
                    (SELECT id FROM git_domain_event_outbox WHERE status='PUBLISHED'
                     AND published_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 day')
                     ORDER BY published_at LIMIT 1000 FOR UPDATE SKIP LOCKED)
                """, publishedRetentionDays);

        Integer alertCountRaw = jdbc.queryForObject("""
                SELECT count(*) FROM git_domain_event_outbox
                WHERE status='FAILED'
                  AND created_at <= CURRENT_TIMESTAMP - (? * INTERVAL '1 day')
                  AND created_at >= CURRENT_TIMESTAMP - (? * INTERVAL '1 day')
                """, Integer.class, failedAlertAfterDays, purgeFailed ? failedRetentionDays : KEPT_DAYS);
        int failedAlerted = alertCountRaw == null ? 0 : alertCountRaw;
        if (failedAlerted > 0) {
            metric("all", "failed_alert", failedAlerted);
            log.warn("Git outbox retention alert: aged FAILED events pending ops review count={} alertAfterDays={} retentionDays={}",
                    failedAlerted, failedAlertAfterDays, purgeFailed ? failedRetentionDays : "none");
        }
        if (!purgeFailed) {
            return new CleanupSummary(publishedPurged, failedAlerted, 0);
        }

        List<String> purgedFailedTypes = jdbc.queryForList("""
                DELETE FROM git_domain_event_outbox WHERE id IN
                    (SELECT id FROM git_domain_event_outbox WHERE status='FAILED'
                     AND created_at < CURRENT_TIMESTAMP - (? * INTERVAL '1 day')
                     ORDER BY created_at LIMIT 1000 FOR UPDATE SKIP LOCKED)
                RETURNING event_type
                """, String.class, failedRetentionDays);
        purgedFailedTypes.forEach(type -> metric(type, "purged_failed", 1));
        if (!purgedFailedTypes.isEmpty()) {
            log.warn("Git outbox retention purged expired FAILED events count={} retentionDays={}",
                    purgedFailedTypes.size(), failedRetentionDays);
        }
        return new CleanupSummary(publishedPurged, failedAlerted, purgedFailedTypes.size());
    }

    private void metric(String type, String outcome, int count) {
        metrics.counter("devflow.gitci.outbox.events", "type", type, "outcome", outcome).increment(count);
    }
    private double depth(String status) {
        try { return jdbc.queryForObject("SELECT count(*) FROM git_domain_event_outbox WHERE status=?", Long.class, status); }
        catch (RuntimeException ex) { return Double.NaN; }
    }
    private double agedFailedDepth() {
        try {
            Long count = jdbc.queryForObject("""
                    SELECT count(*) FROM git_domain_event_outbox
                    WHERE status='FAILED' AND created_at <= CURRENT_TIMESTAMP - (? * INTERVAL '1 day')
                    """, Long.class, failedAlertAfterDays);
            return count == null ? 0.0 : count.doubleValue();
        } catch (RuntimeException ex) { return Double.NaN; }
    }
    private double oldestPendingSeconds() {
        try { return jdbc.queryForObject("SELECT COALESCE(GREATEST(0,EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP-min(created_at)))),0) FROM git_domain_event_outbox WHERE status IN ('PENDING','PROCESSING')", Double.class); }
        catch (RuntimeException ex) { return Double.NaN; }
    }
}
