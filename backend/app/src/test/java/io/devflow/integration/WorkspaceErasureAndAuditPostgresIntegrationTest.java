package io.devflow.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.TaskReferencesRemovedEvent;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.gitci.internal.GitHubAppCleanup;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-064 cross-module PostgreSQL 17 integration tests proving:
 * (a) writer-first and DELETE-first concurrency without deadlock or row resurrection,
 * (b) synchronous Board audit anonymization during account deletion racing with Board writes and workspace DELETE,
 * (c) REPEATABLE_READ cross-source audit merge and unsigned 128-bit UUID tie order parity, and
 * (d) full cross-module rollback on participant failure or duplicate acknowledgement.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.ai.model.chat=none",
                "spring.ai.model.embedding=none",
                "spring.ai.model.image=none",
                "spring.ai.model.moderation=none",
                "spring.ai.model.audio.speech=none",
                "spring.ai.model.audio.transcription=none"
        })
@AutoConfigureMockMvc
@Import(WorkspaceErasureAndAuditPostgresIntegrationTest.ErasureTestHook.class)
class WorkspaceErasureAndAuditPostgresIntegrationTest extends MultiModulePostgresSupport {

    @Autowired private RateLimiterService rateLimiterService;
    @Autowired private ErasureTestHook hook;
    @Autowired private GitHubAppCleanup appCleanup;

    @BeforeEach
    void resetHookAndRateLimits() {
        jdbc.update("DELETE FROM github_app_flows");
        jdbc.update("DELETE FROM github_app_lifecycle_receipts");
        hook.reset();
        rateLimiterService.clearAll();
    }

    @AfterEach
    void clearHook() {
        hook.reset();
    }

    @Test
    void writerFirstAndDeleteFirstConcurrentWithErasureHaveNoDeadlockOrRowResurrection() throws Exception {
        TenantFixture fx = seedStandardFixture();
        seedCrossModuleRows(fx.wsA(), fx.ownerA(), fx.boardA(), fx.taskA1(), REPO_WS_A);
        seedCrossModuleRows(fx.wsB(), fx.ownerB(), fx.boardB(), fx.taskB1(), REPO_WS_B);

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            // --- Arrival order 1: Writer-first, then DELETE ---
            CountDownLatch writerAcquired = new CountDownLatch(1);
            CountDownLatch releaseWriter = new CountDownLatch(1);
            TransactionTemplate tx = new TransactionTemplate(txManager);

            Future<Boolean> writerFuture = pool.submit(() -> Boolean.TRUE.equals(tx.execute(status -> {
                WorkspaceWriteAccessRequestedEvent fence = new WorkspaceWriteAccessRequestedEvent(fx.wsA());
                events.publishEvent(fence);
                assertThat(fence.isGranted()).isTrue();
                writerAcquired.countDown();
                try {
                    assertThat(releaseWriter.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(ex);
                }
                insertTask(fx.colsA().get("TODO"), "Committed Right Before Delete", 99, fx.assigneeA());
                return true;
            })));

            assertThat(writerAcquired.await(5, TimeUnit.SECONDS)).isTrue();

            Future<Integer> deleteFuture = pool.submit(() -> mvc.perform(delete("/api/v1/workspaces/{id}", fx.wsA())
                            .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerA()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("confirmationName", "Workspace A"))))
                    .andReturn()
                    .getResponse()
                    .getStatus());

            // Give DELETE time to queue on exclusive 0x7064 behind the active writer.
            Thread.sleep(150);
            releaseWriter.countDown();

            assertThat(writerFuture.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(deleteFuture.get(10, TimeUnit.SECONDS)).isEqualTo(204);

            assertWorkspaceCompletelyErased(fx.wsA());

            // --- Arrival order 2: DELETE-first, then concurrent writers across modules ---
            CountDownLatch deleteEntered = new CountDownLatch(1);
            CountDownLatch releaseDelete = new CountDownLatch(1);
            hook.pauseOnWorkspace(fx.wsB(), deleteEntered, releaseDelete);

            Future<Integer> deleteBFuture = pool.submit(() -> mvc.perform(delete("/api/v1/workspaces/{id}", fx.wsB())
                            .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerB()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("confirmationName", "Workspace B"))))
                    .andReturn()
                    .getResponse()
                    .getStatus());

            assertThat(deleteEntered.await(5, TimeUnit.SECONDS)).isTrue();

            List<Future<Boolean>> concurrentWriters = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                concurrentWriters.add(pool.submit(() -> Boolean.TRUE.equals(tx.execute(status -> {
                    WorkspaceWriteAccessRequestedEvent fence = new WorkspaceWriteAccessRequestedEvent(fx.wsB());
                    events.publishEvent(fence);
                    if (fence.isGranted()) insertSetupFlow(fx.wsB(), fx.ownerB());
                    return fence.isGranted();
                }))));
            }

            Thread.sleep(150);
            releaseDelete.countDown();

            assertThat(deleteBFuture.get(10, TimeUnit.SECONDS)).isEqualTo(204);
            for (Future<Boolean> f : concurrentWriters) {
                assertThat(f.get(10, TimeUnit.SECONDS)).isFalse();
            }

            assertWorkspaceCompletelyErased(fx.wsB());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void accountDeletionAnonymizesBoardAuditConcurrentlyWithBoardWriteAndWorkspaceDelete() throws Exception {
        TenantFixture fx = seedStandardFixture();
        String rawPassword = "Passw0rd!RaceTest";
        UUID victim = insertUser("victim-race", rawPassword);
        addMember(fx.wsA(), victim, "MEMBER");
        addMember(fx.wsB(), victim, "MEMBER");

        Instant now = Instant.parse("2026-12-10T12:00:00Z");
        UUID auditInWsA = UUID.randomUUID();
        UUID auditInWsB = UUID.randomUUID();
        insertBoardAudit(auditInWsA, fx.wsA(), victim, "CREATE", "TASK", now);
        insertBoardAudit(auditInWsB, fx.wsB(), victim, "UPDATE", "TASK", now);

        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> deleteAccountFuture = pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return eraseAccount(victim, rawPassword);
            });
            Future<Integer> deleteWsAFuture = pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return eraseWorkspaceA(fx);
            });
            Future<Integer> boardWriteWsBFuture = pool.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return mvc.perform(post("/api/v1/columns/{columnId}/tasks", fx.colsB().get("TODO"))
                                .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerB()))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("title", "Concurrent Survives"))))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            start.countDown();
            assertThat(deleteAccountFuture.get(15, TimeUnit.SECONDS)).as("Account deletion").isEqualTo(204);
            assertThat(deleteWsAFuture.get(15, TimeUnit.SECONDS)).as("Workspace A deletion").isEqualTo(204);
            assertThat(boardWriteWsBFuture.get(15, TimeUnit.SECONDS)).as("Board write in Workspace B").isEqualTo(201);

            // wsA is fully erased.
            assertWorkspaceCompletelyErased(fx.wsA());

            // wsB audit row authored by victim is synchronously anonymized to DeletedUser.ID.
            UUID anonymizedActor = jdbc.queryForObject(
                    "SELECT actor_id FROM board_audit_events WHERE id = ?", UUID.class, auditInWsB);
            assertThat(anonymizedActor).isEqualTo(DeletedUser.ID);
        } finally {
            pool.shutdownNow();
        }
    }

    enum WorkspaceAccountOverlap {
        MEMBERSHIP, NOTIFICATION, AUTH_AUDIT, INVITATION_INVITER, INVITATION_ADDRESS
    }

    @ParameterizedTest
    @EnumSource(WorkspaceAccountOverlap.class)
    void workspaceErasureAndAccountDeletionFollowCompatibleLockOrder(WorkspaceAccountOverlap overlap) throws Exception {
        TenantFixture fx = seedStandardFixture();
        String rawPassword = "Passw0rd!LockOrder";
        UUID victim = insertUser("victim-lock-order", rawPassword);
        addMember(fx.wsB(), victim, "MEMBER");
        Instant now = Instant.parse("2026-12-10T12:00:00Z");
        insertBoardAudit(UUID.randomUUID(), fx.wsA(), victim, "CREATE", "TASK", now);
        UUID retainedAudit = UUID.randomUUID();
        insertBoardAudit(retainedAudit, fx.wsB(), victim, "UPDATE", "TASK", now);
        switch (overlap) {
            case MEMBERSHIP -> addMember(fx.wsA(), victim, "MEMBER");
            case NOTIFICATION -> jdbc.update("""
                    INSERT INTO notifications(id, event_id, workspace_id, recipient_id, type, title, content, created_at)
                    VALUES (?, ?, ?, ?, 'TASK_ASSIGNED', 'Assigned', 'Body', ?)
                    """, UUID.randomUUID(), UUID.randomUUID(), fx.wsA(), victim, Timestamp.from(now));
            case AUTH_AUDIT -> insertAuthAudit(UUID.randomUUID(), fx.wsA(), victim, "WORKSPACE_SETTINGS_UPDATED", now);
            case INVITATION_INVITER, INVITATION_ADDRESS -> jdbc.update("""
                    INSERT INTO workspace_invitations(id, workspace_id, email, token_hash, invited_by, expires_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), fx.wsA(),
                    overlap == WorkspaceAccountOverlap.INVITATION_ADDRESS
                            ? jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, victim)
                            : "invitee@test.local",
                    UUID.randomUUID().toString(),
                    overlap == WorkspaceAccountOverlap.INVITATION_INVITER ? victim : fx.ownerA(),
                    Timestamp.from(now));
        }

        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // Workspace-first holds Board audit locks. Account-first has reached the event after deleting the user.
        boolean workspaceFirst = overlap == WorkspaceAccountOverlap.MEMBERSHIP;
        if (workspaceFirst) {
            hook.pauseOnWorkspace(fx.wsA(), paused, release);
        } else {
            hook.pauseOnAccount(victim, paused, release);
        }

        Callable<Integer> eraseAccount = () -> eraseAccount(victim, rawPassword);
        Callable<Integer> eraseWorkspace = () -> eraseWorkspaceA(fx);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = pool.submit(workspaceFirst ? eraseWorkspace : eraseAccount);
            assertThat(paused.await(5, TimeUnit.SECONDS)).as("first erasure reached its transaction hook").isTrue();
            Future<Integer> second = pool.submit(workspaceFirst ? eraseAccount : eraseWorkspace);
            // Let PostgreSQL confirm the second transaction waits for the first before releasing it.
            await().atMost(Duration.ofSeconds(5)).until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(
                        SELECT 1 FROM pg_stat_activity
                        WHERE wait_event_type = 'Lock' AND ? = ANY (pg_blocking_pids(pid))
                    )
                    """, Boolean.class, hook.erasureBackendPid())));

            release.countDown();
            Future<Integer> account = workspaceFirst ? second : first;
            Future<Integer> workspace = workspaceFirst ? first : second;
            assertThat(account.get(15, TimeUnit.SECONDS)).as("account deletion").isEqualTo(204);
            assertThat(workspace.get(15, TimeUnit.SECONDS)).as("workspace deletion").isEqualTo(204);
            assertWorkspaceCompletelyErased(fx.wsA());
            assertThat(jdbc.queryForObject("SELECT actor_id FROM board_audit_events WHERE id = ?",
                    UUID.class, retainedAudit)).isEqualTo(DeletedUser.ID);
            assertThat(jdbc.queryForObject("SELECT client_ip FROM board_audit_events WHERE id = ?",
                    String.class, retainedAudit)).isNull();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private int eraseAccount(UUID victim, String rawPassword) throws Exception {
        return mvc.perform(delete("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, bearer(victim))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("password", rawPassword))))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private int eraseWorkspaceA(TenantFixture fx) throws Exception {
        return mvc.perform(delete("/api/v1/workspaces/{id}", fx.wsA())
                        .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerA()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("confirmationName", "Workspace A"))))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    @Test
    void accountDeletionRacingWithMemberRoleChangeLeavesZeroDeletedUserUuidInSecurityAudit() throws Exception {
        TenantFixture fx = seedStandardFixture();
        String rawPassword = "Passw0rd!AuditScrub";
        UUID victim = insertUser("victim-member-audit", rawPassword);
        addMember(fx.wsB(), victim, "MEMBER");

        // Record an initial MEMBER role-change audit row before the concurrent race.
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .patch("/api/v1/auth/workspaces/{workspaceId}/members/{memberId}/role", fx.wsB(), victim)
                        .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerB()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("role", "ADMIN"))))
                .andExpect(status().isNoContent());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> roleChangeFuture = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                .patch("/api/v1/auth/workspaces/{workspaceId}/members/{memberId}/role", fx.wsB(), victim)
                                .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerB()))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("role", "MEMBER"))))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            Future<Integer> deleteAccountFuture = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mvc.perform(delete("/api/v1/auth/me")
                                .header(HttpHeaders.AUTHORIZATION, bearer(victim))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(json.writeValueAsString(Map.of("password", rawPassword))))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            start.countDown();
            assertThat(deleteAccountFuture.get(15, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(roleChangeFuture.get(15, TimeUnit.SECONDS)).isIn(204, 404);

            // Zero rows in workspace_security_audit_events may retain victim's UUID in actor_id, subject_id, OR resource_id.
            Long leakedRows = jdbc.queryForObject("""
                    SELECT count(*) FROM workspace_security_audit_events
                    WHERE actor_id = ? OR subject_id = ? OR resource_id = ?
                    """, Long.class, victim, victim, victim);
            assertThat(leakedRows).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void repeatableReadCrossSourceAuditMergeAndUnsignedUuidParityOnPostgres17() throws Exception {
        TenantFixture fx = seedStandardFixture();
        Instant tieTs = Instant.parse("2026-12-10T10:00:00Z");
        UUID id7fff = UUID.fromString("7fffffff-ffff-4fff-8fff-ffffffffffff");
        UUID id8000 = UUID.fromString("80000000-0000-4000-8000-000000000001");
        UUID idFfff = UUID.fromString("ffffffff-ffff-4fff-8fff-ffffffffffff");

        insertAuthAudit(id7fff, fx.wsA(), fx.ownerA(), "WORKSPACE_SETTINGS_UPDATED", tieTs);
        insertAuthAudit(id8000, fx.wsA(), fx.ownerA(), "WORKSPACE_MEMBER_ROLE_CHANGED", tieTs);
        insertBoardAudit(idFfff, fx.wsA(), fx.ownerA(), "CREATE", "TASK", tieTs);

        mvc.perform(get("/api/v1/audit-logs")
                        .param("workspaceId", fx.wsA().toString())
                        .param("cutoff", "2026-12-10T10:05:00Z")
                        .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerA())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].id").value("AUTH:" + id8000))
                .andExpect(jsonPath("$.items[0].source").value("AUTH"))
                .andExpect(jsonPath("$.items[1].id").value("AUTH:" + id7fff))
                .andExpect(jsonPath("$.items[1].source").value("AUTH"))
                .andExpect(jsonPath("$.items[2].id").value("BOARD:" + idFfff))
                .andExpect(jsonPath("$.items[2].source").value("BOARD"));
    }

    @Test
    void erasureRollsBackAllModulesOnParticipantFailureOrDuplicateAck() throws Exception {
        TenantFixture fx = seedStandardFixture();
        seedCrossModuleRows(fx.wsA(), fx.ownerA(), fx.boardA(), fx.taskA1(), REPO_WS_A);

        long receiptsBefore = countRows("workspace_erasure_receipts");

        // Failure injected for each of the 4 participants rolls back everything cleanly with 503.
        for (WorkspaceErasureRequestedEvent.Participant participant : WorkspaceErasureRequestedEvent.Participant.values()) {
            hook.failOn(fx.wsA(), "injected failure for " + participant);
            mvc.perform(delete("/api/v1/workspaces/{id}", fx.wsA())
                            .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerA()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("confirmationName", "Workspace A"))))
                    .andExpect(status().isServiceUnavailable());
            hook.reset();

            assertWorkspaceIntact(fx.wsA());
            assertThat(countRows("workspace_erasure_receipts")).isEqualTo(receiptsBefore);
        }

        // Duplicate acknowledgement fails closed and rolls back everything with 503.
        hook.duplicateAck(fx.wsA(), WorkspaceErasureRequestedEvent.Participant.BOARD);
        mvc.perform(delete("/api/v1/workspaces/{id}", fx.wsA())
                        .header(HttpHeaders.AUTHORIZATION, bearer(fx.ownerA()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("confirmationName", "Workspace A"))))
                .andExpect(status().isServiceUnavailable());
        hook.reset();

        assertWorkspaceIntact(fx.wsA());
        assertThat(countRows("workspace_erasure_receipts")).isEqualTo(receiptsBefore);
    }

    @Test
    void taskAndAccountErasurePurgeOnlyMatchingDraftData() throws Exception {
        TenantFixture fx = seedStandardFixture();
        String password = "Passw0rd!EraseTest";
        UUID victim = insertUser("victim-draft", password);
        addMember(fx.wsB(), victim, "MEMBER");
        insertDraft(fx.wsA(), fx.ownerA(), REPO_WS_A, fx.taskA1());
        insertDraft(fx.wsB(), victim, REPO_WS_B, fx.taskB1());
        insertSetupFlow(fx.wsA(), fx.ownerA());
        insertSetupFlow(fx.wsB(), victim);

        new TransactionTemplate(txManager).executeWithoutResult(status ->
                events.publishEvent(new TaskReferencesRemovedEvent(Set.of(fx.taskA1()))));
        assertThat(countForWorkspace("github_app_flows", "actor_id", fx.ownerA())).isOne();
        assertThat(countRows("github_draft_previews")).isOne();
        assertThat(countForWorkspace("github_draft_operations", "task_id", fx.taskA1())).isZero();
        assertThat(countForWorkspace("github_draft_operations", "task_id", fx.taskB1())).isOne();

        assertThat(eraseAccount(victim, password)).isEqualTo(204);
        assertThat(countForWorkspace("github_app_flows", "actor_id", victim)).isZero();
        assertThat(countForWorkspace("github_app_flows", "actor_id", fx.ownerA())).isOne();
        assertThat(countRows("github_draft_previews")).isZero();
        assertThat(countRows("github_draft_operations")).isZero();
        assertThat(countForWorkspace("repositories", "id", REPO_WS_B)).isOne();
    }

    @Test
    void reviewedContentAndOriginalDeadlinesCannotBeRewritten() {
        TenantFixture fx = seedStandardFixture();
        insertDraft(fx.wsA(), fx.ownerA(), REPO_WS_A, fx.taskA1());
        for (String mutation : List.of(
                "UPDATE github_draft_previews SET patch_envelope=decode('ffee','hex')",
                "UPDATE github_draft_operations SET resume_until=resume_until+interval '1 minute'",
                "UPDATE github_app_flows SET actor_id=gen_random_uuid()",
                "UPDATE github_app_flows SET consumed_at=null,token_envelope=null")) {
            assertThatThrownBy(() -> jdbc.update(mutation)).as(mutation)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
        jdbc.update("UPDATE github_draft_operations SET stage='COMPLETE',terminal_at=now()");
        assertThatThrownBy(() -> jdbc.update("UPDATE github_draft_operations SET terminal_at=null"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void expiryPurgesContentAndGrantsBeforeOutcomesWithoutTouchingLiveRows() {
        TenantFixture fx = seedStandardFixture();
        insertDraft(fx.wsA(), fx.ownerA(), REPO_WS_A, fx.taskA1(), "10 minutes");
        insertDraft(fx.wsB(), fx.ownerB(), REPO_WS_B, fx.taskB1());
        insertDraft(fx.wsA(), fx.ownerA(), REPO_WS_A, fx.taskA1(), "31 days");
        insertDraft(fx.wsA(), fx.ownerA(), REPO_WS_A, fx.taskA1(), "30 days 1 minute");
        jdbc.update("""
                UPDATE github_draft_operations SET terminal_at=created_at
                WHERE created_at < now()-interval '30 days' AND resume_until > now()-interval '30 days'
                """);
        jdbc.update("""
                INSERT INTO github_app_lifecycle_receipts(delivery_id,payload_sha256,received_at)
                VALUES ('old',repeat('a',64),now()-interval '2 days'), ('live',repeat('b',64),now())
                """);
        appCleanup.clean();
        appCleanup.clean();
        assertThat(countForWorkspace("github_app_flows", "workspace_id", fx.wsA())).isZero();
        assertThat(countForWorkspace("github_app_flows", "workspace_id", fx.wsB())).isOne();
        assertThat(countForWorkspace("github_draft_previews", "task_id", fx.taskB1())).isOne();
        assertThat(countRows("github_draft_previews")).isOne();
        assertThat(countForWorkspace("github_draft_operations", "workspace_id", fx.wsA())).isOne();
        assertThat(countForWorkspace("github_draft_operations", "workspace_id", fx.wsB())).isOne();
        assertThat(jdbc.queryForList("SELECT delivery_id FROM github_app_lifecycle_receipts", String.class))
                .containsExactly("live");
    }

    private void insertDraft(UUID workspace, UUID actor, UUID repository, UUID task) {
        insertDraft(workspace, actor, repository, task, "0 seconds");
    }

    private void insertDraft(UUID workspace, UUID actor, UUID repository, UUID task, String age) {
        jdbc.update("""
                WITH timing AS (SELECT now()-cast(? AS interval) AS started), grant_row AS (
                    INSERT INTO github_app_flows(workspace_id,actor_id,intent,state_hash,browser_hash,expires_at,
                                                 repository_id,task_id,created_at,consumed_at,token_envelope)
                    SELECT ?,?,'DRAFT',repeat(md5(gen_random_uuid()::text),2),repeat('b',64),started+interval '5 minutes',
                            ?,?,started,started,decode('abcd','hex') FROM timing
                    RETURNING *
                ), preview AS (
                    INSERT INTO github_draft_previews(flow_id,repository_id,task_id,grant_expires_at,pipeline_id,
                        run_attempt,binding_revision,opt_in_revision,base_ref,base_sha,base_tree_sha,digest,
                        file_count,diff_bytes,patch_envelope,created_at,expires_at)
                    SELECT id,repository_id,task_id,expires_at,gen_random_uuid(),1,1,1,'main',repeat('c',40),
                        repeat('d',40),repeat('e',64),1,100,decode('abcd','hex'),created_at,expires_at FROM grant_row
                    RETURNING *
                )
                INSERT INTO github_draft_operations(preview_id,workspace_id,repository_id,task_id,actor_id,
                    binding_revision,base_sha,stage,created_at,resume_until)
                SELECT p.id,g.workspace_id,g.repository_id,g.task_id,g.actor_id,p.binding_revision,
                    p.base_sha,'RECONCILE',p.created_at,p.expires_at FROM grant_row g JOIN preview p ON p.flow_id=g.id
                """, age, workspace, actor, repository, task);
    }

    private void insertSetupFlow(UUID workspace, UUID actor) {
        jdbc.update("""
                INSERT INTO github_app_flows(workspace_id,actor_id,intent,state_hash,browser_hash,expires_at)
                VALUES (?,?,'SETUP',repeat(md5(gen_random_uuid()::text),2),repeat('b',64),now()+interval '5 minutes')
                """, workspace, actor);
    }

    private void seedCrossModuleRows(UUID wsId, UUID actorId, UUID boardId, UUID taskId, UUID repository) {
        Instant now = Instant.parse("2026-12-10T09:00:00Z");
        insertSetupFlow(wsId, actorId);
        insertDraft(wsId, actorId, repository, taskId);
        insertAuthAudit(UUID.randomUUID(), wsId, actorId, "WORKSPACE_SETTINGS_UPDATED", now);
        insertBoardAudit(UUID.randomUUID(), wsId, actorId, "CREATE", "TASK", now);
        jdbc.update("""
                INSERT INTO notifications(id, event_id, workspace_id, recipient_id, type, title, content, created_at)
                VALUES (?, ?, ?, ?, 'TASK_ASSIGNED', 'Assigned', 'Body', ?)
                """, UUID.randomUUID(), UUID.randomUUID(), wsId, actorId, Timestamp.from(now));
        jdbc.update("""
                INSERT INTO ai_deadline_risk_flags(task_id, due_date, assignee_id, workspace_id, severity, severity_rank, flagged_at)
                VALUES (?, ?, ?, ?, 'HIGH', 3, ?)
                """, taskId, Timestamp.from(now.plusSeconds(3600)), actorId, wsId, Timestamp.from(now));
    }

    private void assertWorkspaceCompletelyErased(UUID wsId) {
        assertThat(countForWorkspace("github_app_flows", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("github_draft_operations", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("workspaces", "id", wsId)).isZero();
        assertThat(countForWorkspace("workspace_members", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("workspace_invitations", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("workspace_security_audit_events", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("boards", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("board_audit_events", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("board_task_key_counters", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("repositories", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("notifications", "workspace_id", wsId)).isZero();
        assertThat(countForWorkspace("ai_deadline_risk_flags", "workspace_id", wsId)).isZero();
    }

    private void assertWorkspaceIntact(UUID wsId) {
        assertThat(countForWorkspace("github_app_flows", "workspace_id", wsId)).isEqualTo(2);
        assertThat(countForWorkspace("github_draft_operations", "workspace_id", wsId)).isOne();
        assertThat(countForWorkspace("workspaces", "id", wsId)).isEqualTo(1);
        assertThat(countForWorkspace("workspace_members", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
        assertThat(countForWorkspace("workspace_security_audit_events", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
        assertThat(countForWorkspace("boards", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
        assertThat(countForWorkspace("board_audit_events", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
        assertThat(countForWorkspace("repositories", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
        assertThat(countForWorkspace("notifications", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
        assertThat(countForWorkspace("ai_deadline_risk_flags", "workspace_id", wsId)).isGreaterThanOrEqualTo(1);
    }

    private long countForWorkspace(String table, String column, UUID wsId) {
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " WHERE " + column + " = ?", Long.class, wsId);
        return count == null ? 0L : count;
    }

    private void insertAuthAudit(UUID id, UUID wsId, UUID actorId, String action, Instant createdAt) {
        jdbc.update("""
                INSERT INTO workspace_security_audit_events(
                    id, workspace_id, action, resource_type, resource_id, actor_kind, actor_id,
                    subject_id, changed_fields, created_at)
                VALUES (?, ?, ?, 'WORKSPACE', ?, 'USER', ?, NULL, '["name"]', ?)
                """, id, wsId, action, wsId, actorId, Timestamp.from(createdAt));
    }

    private void insertBoardAudit(
            UUID id, UUID wsId, UUID actorId, String action, String resourceType, Instant createdAt) {
        jdbc.update("""
                INSERT INTO board_audit_events(
                    id, workspace_id, actor_id, action, resource_type, resource_id, correlation_id,
                    client_ip, changed_fields, cause, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, '10.1.2.3', '["title"]', 'MANUAL', ?, ?)
                """, id, wsId, actorId, action, resourceType, UUID.randomUUID(), UUID.randomUUID(),
                Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    @Component
    static class ErasureTestHook {
        private final JdbcTemplate jdbc;
        private final AtomicReference<Integer> erasureBackendPid = new AtomicReference<>();
        private final AtomicReference<UUID> pauseWorkspace = new AtomicReference<>();
        private final AtomicReference<UUID> pauseUser = new AtomicReference<>();
        private final AtomicReference<CountDownLatch> enteredLatch = new AtomicReference<>();
        private final AtomicReference<CountDownLatch> releaseLatch = new AtomicReference<>();
        private final AtomicReference<UUID> failWorkspace = new AtomicReference<>();
        private final AtomicReference<String> failMessage = new AtomicReference<>();
        private final AtomicReference<UUID> dupWorkspace = new AtomicReference<>();
        private final AtomicReference<WorkspaceErasureRequestedEvent.Participant> dupParticipant =
                new AtomicReference<>();

        ErasureTestHook(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        int erasureBackendPid() {
            return erasureBackendPid.get();
        }

        void pauseOnWorkspace(UUID wsId, CountDownLatch entered, CountDownLatch release) {
            pauseWorkspace.set(wsId);
            enteredLatch.set(entered);
            releaseLatch.set(release);
        }

        void pauseOnAccount(UUID userId, CountDownLatch entered, CountDownLatch release) {
            pauseUser.set(userId);
            enteredLatch.set(entered);
            releaseLatch.set(release);
        }

        void failOn(UUID wsId, String message) {
            failWorkspace.set(wsId);
            failMessage.set(message);
        }

        void duplicateAck(UUID wsId, WorkspaceErasureRequestedEvent.Participant participant) {
            dupWorkspace.set(wsId);
            dupParticipant.set(participant);
        }

        void reset() {
            erasureBackendPid.set(null);
            pauseWorkspace.set(null);
            pauseUser.set(null);
            enteredLatch.set(null);
            releaseLatch.set(null);
            failWorkspace.set(null);
            failMessage.set(null);
            dupWorkspace.set(null);
            dupParticipant.set(null);
        }

        @EventListener
        @Order(Ordered.LOWEST_PRECEDENCE)
        @Transactional(propagation = Propagation.MANDATORY)
        public void onWorkspaceErasure(WorkspaceErasureRequestedEvent event) {
            if (event.workspaceId().equals(pauseWorkspace.get())) {
                assertThat(event.acknowledgedParticipants()).contains(WorkspaceErasureRequestedEvent.Participant.BOARD);
                pauseErasure();
            }
            if (event.workspaceId().equals(failWorkspace.get())) {
                throw new IllegalStateException(failMessage.get());
            }
            if (event.workspaceId().equals(dupWorkspace.get()) && dupParticipant.get() != null) {
                event.acknowledge(dupParticipant.get());
            }
        }

        @EventListener
        @Order(Ordered.HIGHEST_PRECEDENCE)
        @Transactional(propagation = Propagation.MANDATORY)
        public void onAccountErasure(UserAccountDeletedEvent event) {
            if (event.userId().equals(pauseUser.get())) {
                pauseErasure();
            }
        }

        private void pauseErasure() {
            erasureBackendPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
            enteredLatch.get().countDown();
            try {
                assertThat(releaseLatch.get().await(10, TimeUnit.SECONDS)).as("release erasure hook").isTrue();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Erasure hook interrupted", ex);
            }
        }
    }
}
