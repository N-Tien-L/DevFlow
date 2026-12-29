package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.common.event.EventTypes;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-047 integration test validating:
 * 1) Authenticated admin/ops FAILED outbox listing and single/filtered requeue (RBAC, anti-IDOR, audit, metrics).
 * 2) Two-stage FAILED retention policy (alert first via gauge/WARN/metric, purge only after retention window).
 * 3) Fixed lease budget (batchSize=10, leaseSeconds=120, per-row batch lease renewal preventing starvation).
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.outbox.batch-size=10",
        "devflow.gitci.outbox.lease-seconds=120",
        "devflow.gitci.outbox.published-retention-days=7",
        "devflow.gitci.outbox.failed-alert-after-days=1",
        "devflow.gitci.outbox.failed-retention-days=30",
        "devflow.gitci.outbox.ops.rate-limit.capacity=100"
})
class GitOutboxOpsAndRetentionIntegrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t047")
            .withUsername("devflow")
            .withPassword("devflow_t047_test");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private GitDomainEventOutbox outbox;
    @Autowired private MeterRegistry metrics;

    private UUID ownerA;
    private UUID memberA;
    private UUID outsiderB;
    private UUID wsA;
    private UUID wsB;
    private UUID repoA1;
    private UUID repoA2;
    private UUID repoB1;

    @BeforeEach
    void setup() {
        jdbc.update("DELETE FROM git_domain_event_outbox");
        jdbc.update("DELETE FROM repositories");
        jdbc.update("DELETE FROM workspace_members");
        jdbc.update("DELETE FROM workspaces");
        jdbc.update("DELETE FROM users");

        ownerA = insertUser("owner-a");
        memberA = insertUser("member-a");
        outsiderB = insertUser("outsider-b");
        wsA = insertWorkspace(ownerA, "WS A");
        wsB = insertWorkspace(outsiderB, "WS B");
        addMember(wsA, ownerA, "OWNER");
        addMember(wsA, memberA, "MEMBER");
        addMember(wsB, outsiderB, "OWNER");

        repoA1 = insertRepo(wsA, "47001", "devflow/repo-a1");
        repoA2 = insertRepo(wsA, "47002", "devflow/repo-a2");
        repoB1 = insertRepo(wsB, "47003", "other/repo-b1");
    }

    @Test
    void enforcesAuthRbacAntiIdorAndRequeuesFailedEventsByIdAndByFilterWithAuditLog() throws Exception {
        UUID failedCommitA1 = insertOutboxRow(repoA1, wsA, EventTypes.GIT_COMMIT_LINKED, "a".repeat(40),
                "FAILED", 8, Instant.now().minus(2, ChronoUnit.HOURS), null);
        UUID failedPrA1 = insertOutboxRow(repoA1, wsA, EventTypes.GIT_PR_OPENED, "101",
                "FAILED", 8, Instant.now().minus(1, ChronoUnit.HOURS), null);
        UUID failedPrA2 = insertOutboxRow(repoA2, wsA, EventTypes.GIT_PR_MERGED, "102",
                "FAILED", 8, Instant.now().minus(30, ChronoUnit.MINUTES), null);
        UUID failedB1 = insertOutboxRow(repoB1, wsB, EventTypes.GIT_COMMIT_LINKED, "b".repeat(40),
                "FAILED", 8, Instant.now().minus(1, ChronoUnit.HOURS), null);

        // Unauthenticated -> 401
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/outbox/failed", wsA))
                .andExpect(status().isUnauthorized());

        // Outsider -> 404 anti-IDOR
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/outbox/failed", wsA)
                        .header("Authorization", bearer(outsiderB)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WORKSPACE_NOT_FOUND"));

        // Non-admin MEMBER -> 403 WORKSPACE_ADMIN_REQUIRED
        mvc.perform(get("/api/v1/gitci/workspaces/{ws}/outbox/failed", wsA)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ADMIN_REQUIRED"));
        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/outbox/failed/{id}/requeue", wsA, failedCommitA1)
                        .header("Authorization", bearer(memberA)))
                .andExpect(status().isForbidden());

        // OWNER lists FAILED events in wsA only (3 rows, never sees wsB's row or actor_github_id)
        MvcResult listRes = mvc.perform(get("/api/v1/gitci/workspaces/{ws}/outbox/failed", wsA)
                        .header("Authorization", bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andReturn();
        assertThat(listRes.getResponse().getContentAsString()).doesNotContain("actorGithubId", "actor_github_id");

        // Cross-workspace requeue attempt -> 404 OUTBOX_EVENT_NOT_FOUND
        mvc.perform(post("/api/v1/gitci/workspaces/{ws}/outbox/failed/{id}/requeue", wsA, failedB1)
                        .header("Authorization", bearer(ownerA)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("OUTBOX_EVENT_NOT_FOUND"));

        // Capture structured audit logs during single + filtered requeue
        Logger opsLogger = (Logger) LoggerFactory.getLogger(GitOutboxOpsService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        opsLogger.addAppender(appender);
        try {
            double requeuedBefore = metrics.counter("devflow.gitci.outbox.events",
                    "type", EventTypes.GIT_COMMIT_LINKED, "outcome", "requeued").count();

            // Single requeue by ID
            mvc.perform(post("/api/v1/gitci/workspaces/{ws}/outbox/failed/{id}/requeue", wsA, failedCommitA1)
                            .header("Authorization", bearer(ownerA)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.requeuedCount").value(1))
                    .andExpect(jsonPath("$.requeuedIds[0]").value(failedCommitA1.toString()));

            assertThat(jdbc.queryForObject("SELECT status FROM git_domain_event_outbox WHERE id=?",
                    String.class, failedCommitA1)).isEqualTo("PENDING");
            assertThat(jdbc.queryForObject("SELECT attempts FROM git_domain_event_outbox WHERE id=?",
                    Integer.class, failedCommitA1)).isZero();
            assertThat(metrics.counter("devflow.gitci.outbox.events",
                    "type", EventTypes.GIT_COMMIT_LINKED, "outcome", "requeued").count())
                    .isEqualTo(requeuedBefore + 1);

            // Second requeue of same ID (now PENDING) -> 404
            mvc.perform(post("/api/v1/gitci/workspaces/{ws}/outbox/failed/{id}/requeue", wsA, failedCommitA1)
                            .header("Authorization", bearer(ownerA)))
                    .andExpect(status().isNotFound());

            // Filtered bulk requeue: repositoryId=repoA1, eventType=git.pr_opened, limit=10
            mvc.perform(post("/api/v1/gitci/workspaces/{ws}/outbox/failed/requeue", wsA)
                            .header("Authorization", bearer(ownerA))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "repositoryId", repoA1.toString(),
                                    "eventType", EventTypes.GIT_PR_OPENED,
                                    "limit", 10))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.requeuedCount").value(1))
                    .andExpect(jsonPath("$.requeuedIds[0]").value(failedPrA1.toString()));

            // repoA2 and wsB rows stay FAILED
            assertThat(jdbc.queryForObject("SELECT status FROM git_domain_event_outbox WHERE id=?",
                    String.class, failedPrA2)).isEqualTo("FAILED");
            assertThat(jdbc.queryForObject("SELECT status FROM git_domain_event_outbox WHERE id=?",
                    String.class, failedB1)).isEqualTo("FAILED");

            // Invalid filter -> 400 RFC 7807 ProblemDetail
            mvc.perform(post("/api/v1/gitci/workspaces/{ws}/outbox/failed/requeue", wsA)
                            .header("Authorization", bearer(ownerA))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("eventType", "bad.type"))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

            // Verify structured audit log entries recorded both single and filter requeues
            List<String> auditMessages = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .filter(msg -> msg.contains("AUDIT gitci.outbox.requeue"))
                    .toList();
            assertThat(auditMessages).hasSize(2);
            assertThat(auditMessages.get(0)).contains("mode=single", "actorId=" + ownerA, "requeuedCount=1");
            assertThat(auditMessages.get(1)).contains("mode=filter", "actorId=" + ownerA, "requeuedCount=1");
        } finally {
            opsLogger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void retentionAlertsAgedFailedRowsBeforePurgingExpiredOnes() {
        Instant now = Instant.now();
        UUID freshFailed = insertOutboxRow(repoA1, wsA, EventTypes.GIT_COMMIT_LINKED, "1".repeat(40),
                "FAILED", 8, now.minus(2, ChronoUnit.HOURS), null);
        UUID agedFailed = insertOutboxRow(repoA1, wsA, EventTypes.GIT_PR_OPENED, "201",
                "FAILED", 8, now.minus(5, ChronoUnit.DAYS), null);
        UUID expiredFailed = insertOutboxRow(repoA1, wsA, EventTypes.GIT_PR_MERGED, "202",
                "FAILED", 8, now.minus(35, ChronoUnit.DAYS), null);
        UUID expiredPublished = insertOutboxRow(repoA1, wsA, EventTypes.GIT_COMMIT_LINKED, "2".repeat(40),
                "PUBLISHED", 1, now.minus(10, ChronoUnit.DAYS), now.minus(10, ChronoUnit.DAYS));

        // Before cleanup: agedFailed + expiredFailed = 2 aged FAILED rows visible in alert gauge
        Double agedGauge = metrics.find("devflow.gitci.outbox.failed.aged").gauge().value();
        assertThat(agedGauge).isEqualTo(2.0);

        GitDomainEventOutbox.CleanupSummary summary = outbox.cleanWithSummary();
        assertThat(summary.publishedPurged()).isEqualTo(1);
        assertThat(summary.failedAlerted()).isEqualTo(1);
        assertThat(summary.failedPurged()).isEqualTo(1);

        // Fresh and aged FAILED rows survive; expired FAILED and expired PUBLISHED are purged
        assertThat(rowExists(freshFailed)).isTrue();
        assertThat(rowExists(agedFailed)).isTrue();
        assertThat(rowExists(expiredFailed)).isFalse();
        assertThat(rowExists(expiredPublished)).isFalse();
    }

    @Test
    void claimRespectsSmallBatchSizeLongLeaseAndRenewsBatchLeaseBeforePublishingEachRow() {
        for (int i = 0; i < 12; i++) {
            insertOutboxRow(repoA1, wsA, EventTypes.GIT_COMMIT_LINKED,
                    String.format("%040d", i + 1), "PENDING", 0, Instant.now().minusSeconds(60 - i), null);
        }

        List<GitDomainEventOutbox.Entry> claimed = outbox.claim();
        assertThat(claimed).hasSize(10); // Bounded by batchSize=10 (not 50)

        UUID token = claimed.get(0).token();
        Instant initialLease = jdbc.queryForObject(
                "SELECT lease_until FROM git_domain_event_outbox WHERE id=?",
                Timestamp.class, claimed.get(9).id()).toInstant();
        assertThat(Duration.between(Instant.now(), initialLease).toSeconds()).isGreaterThanOrEqualTo(100);

        // Simulate time passing so batch lease drops to 5s remaining; publishing row 0 must extend row 9's lease back to ~120s!
        jdbc.update("UPDATE git_domain_event_outbox SET lease_until = CURRENT_TIMESTAMP + INTERVAL '5 seconds' WHERE claim_token = ?", token);
        outbox.publish(claimed.get(0));

        Instant renewedLeaseForLastRow = jdbc.queryForObject(
                "SELECT lease_until FROM git_domain_event_outbox WHERE id=?",
                Timestamp.class, claimed.get(9).id()).toInstant();
        assertThat(Duration.between(Instant.now(), renewedLeaseForLastRow).toSeconds()).isGreaterThanOrEqualTo(100);
    }

    private boolean rowExists(UUID id) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM git_domain_event_outbox WHERE id=?", Integer.class, id);
        return count != null && count > 0;
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status) VALUES (?, ?, 'hash', ?, 'ACTIVE')",
                id, prefix + "-" + id + "@devflow.test", "User " + prefix);
        return id;
    }

    private UUID insertWorkspace(UUID ownerId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, ?, ?, ?)",
                id, name, "ws-" + id, ownerId);
        return id;
    }

    private void addMember(UUID wsId, UUID userId, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, ?)", wsId, userId, role);
    }

    private UUID insertRepo(UUID wsId, String remoteId, String name) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id, workspace_id, provider, remote_repo_id, name, repository_url, webhook_secret_ref)
                VALUES (?, ?, 'GITHUB', ?, ?, ?, 'test:t047')
                """, id, wsId, remoteId, name, "https://github.com/" + name);
        return id;
    }

    private UUID insertOutboxRow(UUID repoId, UUID wsId, String eventType, String objectKey,
                                 String status, int attempts, Instant createdAt, Instant publishedAt) {
        UUID id = UUID.randomUUID();
        String prUrl = EventTypes.GIT_COMMIT_LINKED.equals(eventType) ? null : "https://github.com/devflow/repo/pull/" + objectKey;
        String author = EventTypes.GIT_COMMIT_LINKED.equals(eventType) ? "dev-xuan" : null;
        jdbc.update("""
                INSERT INTO git_domain_event_outbox(id, repository_id, workspace_id, task_id, event_type,
                    git_object_key, repo, pr_url, author, occurred_at, status, attempts, next_attempt_at,
                    created_at, published_at)
                VALUES (?, ?, ?, ?, ?, ?, 'devflow/repo', ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, ?, ?)
                """, id, repoId, wsId, UUID.randomUUID(), eventType, objectKey, prUrl, author,
                Timestamp.from(createdAt), status, attempts, Timestamp.from(createdAt),
                publishedAt == null ? null : Timestamp.from(publishedAt));
        return id;
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, userId + "@devflow.test", 0);
    }
}
