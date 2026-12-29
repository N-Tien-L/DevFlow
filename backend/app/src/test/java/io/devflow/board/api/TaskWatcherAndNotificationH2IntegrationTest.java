package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.TaskWatcherService;
import io.devflow.common.event.CiFailureSummarizedEvent;
import io.devflow.common.event.EventTypes;
import io.devflow.common.event.GitPrOpenedEvent;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.common.event.TaskWatcherSubscribedEvent;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.NotificationRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T-065 end-to-end H2 API & cross-module integration tests covering watcher subscriptions
 * (idempotency, 100-watcher cap, membership checks, archived conflicts, rate limiting,
 * rollback suppression) and Board -> Notification watcher alert delivery without self-loops.
 */
@SpringBootTest(properties = {
        "devflow.board.rate-limit.capacity=15"
})
@AutoConfigureMockMvc
class TaskWatcherAndNotificationH2IntegrationTest {

    @TestConfiguration
    static class ProbeConfig {
        @Bean
        WatcherEventProbe watcherEventProbe() {
            return new WatcherEventProbe();
        }
    }

    static class WatcherEventProbe {
        private final List<TaskWatcherSubscribedEvent> events = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(TaskWatcherSubscribedEvent event) {
            events.add(event);
        }

        void clear() {
            events.clear();
        }

        List<TaskWatcherSubscribedEvent> captured() {
            return new ArrayList<>(events);
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private ObjectMapper json;
    @Autowired private WatcherEventProbe probe;
    @Autowired private TaskWatcherService watcherService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private ApplicationEventPublisher eventPublisher;
    @MockitoBean private NotificationRepository notificationRepository;

    private final List<DeliveredNotification> deliveredNotifications = new CopyOnWriteArrayList<>();
    private final Set<String> deliveredKeys = ConcurrentHashMap.newKeySet();

    private record DeliveredNotification(UUID recipientId, NotificationResponse notification) {
    }

    private UUID workspace;
    private UUID actorA;
    private UUID watcherB;
    private UUID assigneeC;
    private UUID mentionedM;
    private UUID outsider;
    private UUID board;
    private UUID todoColumn;
    private UUID doneColumn;
    private UUID task;

    @BeforeEach
    void setUp() {
        // Flyway is disabled on H2. Exercise real preference reads and receipt deduplication
        // alongside the existing inbox spy. PostgreSQL tests cover the full delivery schema.
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS notification_preferences (
                    user_id UUID PRIMARY KEY, version BIGINT, zone_id VARCHAR(100), digest_time TIME, digest_retry_after TIMESTAMP WITH TIME ZONE,
                    digest_cutoff_at TIMESTAMP WITH TIME ZONE, next_due_at TIMESTAMP WITH TIME ZONE,
                    push_enabled BOOLEAN NOT NULL DEFAULT TRUE, quiet_hours_enabled BOOLEAN NOT NULL DEFAULT FALSE,
                    quiet_hours_start TIME NOT NULL DEFAULT '22:00', quiet_hours_end TIME NOT NULL DEFAULT '07:00',
                    critical_bypass_enabled BOOLEAN NOT NULL DEFAULT TRUE, snooze_until TIMESTAMP WITH TIME ZONE,
                    email_language VARCHAR(2) NOT NULL DEFAULT 'vi')
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS notification_channels (
                    user_id UUID, category VARCHAR(32), in_app BOOLEAN, email_mode VARCHAR(16),
                    PRIMARY KEY (user_id, category))
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS notification_mutes (
                    user_id UUID, workspace_id UUID, scope VARCHAR(16), target_id UUID,
                    PRIMARY KEY (user_id, workspace_id, scope, target_id))
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS notification_receipts (
                    event_id UUID, recipient_id UUID, received_at TIMESTAMP WITH TIME ZONE,
                    PRIMARY KEY (event_id, recipient_id))
                """);
        deliveredNotifications.clear();
        deliveredKeys.clear();
        Mockito.reset(notificationRepository);
        Mockito.when(notificationRepository.insert(
                        ArgumentMatchers.any(UUID.class), ArgumentMatchers.any(NotificationResponse.class)))
                .thenAnswer(invocation -> {
                    UUID recipientId = invocation.getArgument(0);
                    NotificationResponse notification = invocation.getArgument(1);
                    String key = notification.eventId() + ":" + recipientId;
                    if (deliveredKeys.add(key)) {
                        deliveredNotifications.add(new DeliveredNotification(recipientId, notification));
                        return true;
                    }
                    return false;
                });
        probe.clear();
        actorA = insertUser("actor");
        watcherB = insertUser("watcher");
        assigneeC = insertUser("assignee");
        mentionedM = insertUser("mentioned");
        outsider = insertUser("outsider");
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        todoColumn = UUID.randomUUID();
        doneColumn = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Watcher WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspace, "watch-" + workspace, actorA);
        for (UUID member : List.of(actorA, watcherB, assigneeC, mentionedM)) {
            jdbc.update("""
                    INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                    VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), workspace, member, member.equals(actorA) ? "OWNER" : "MEMBER");
        }
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Watcher Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'To Do', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, todoColumn, board);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'Done', 1, 'DONE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, doneColumn, board);
        task = insertTask(todoColumn, "Watchable Card", assigneeC, 0);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void subscribesAndUnsubscribesIdempotentlyWithDurablePersistenceAndEventSemantics() throws Exception {
        String authB = bearer(watcherB);

        // Initial state: 0 watchers, watching=false.
        mvc.perform(get("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.taskId").value(task.toString()))
                .andExpect(jsonPath("$.watcherCount").value(0))
                .andExpect(jsonPath("$.watching").value(false))
                .andExpect(jsonPath("$.watcherIds.length()").value(0));

        // First subscribe: 201 Created, emits exactly one after-commit TaskWatcherSubscribedEvent, no self-notification.
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authB))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.watcherCount").value(1))
                .andExpect(jsonPath("$.watching").value(true))
                .andExpect(jsonPath("$.watcherIds[0]").value(watcherB.toString()));

        assertThat(probe.captured()).hasSize(1);
        TaskWatcherSubscribedEvent emitted = probe.captured().get(0);
        assertThat(emitted.taskId()).isEqualTo(task);
        assertThat(emitted.boardId()).isEqualTo(board);
        assertThat(emitted.workspaceId()).isEqualTo(workspace);
        assertThat(emitted.watcherUserId()).isEqualTo(watcherB);
        assertThat(emitted.actorId()).isEqualTo(watcherB);
        assertThat(notificationCount(watcherB, EventTypes.TASK_WATCHER_SUBSCRIBED)).isZero();

        // Idempotent repeat subscribe: 200 OK, no duplicate row, no second event emitted.
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.watcherCount").value(1))
                .andExpect(jsonPath("$.watching").value(true));
        assertThat(probe.captured()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_watchers WHERE task_id = ?",
                Long.class, task)).isEqualTo(1L);

        // Unsubscribe twice idempotently: 204 both times.
        mvc.perform(delete("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authB))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authB))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.watcherCount").value(0))
                .andExpect(jsonPath("$.watching").value(false));
    }

    @Test
    void enforcesCapArchivedStateMembershipRateLimitsAndRollbackSuppression() throws Exception {
        String authA = bearer(actorA);
        String outsiderAuth = bearer(outsider);

        // Unauthenticated and outsider blocked cleanly without emitting events.
        mvc.perform(get("/api/v1/tasks/{taskId}/watchers", task)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", outsiderAuth))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", outsiderAuth))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", outsiderAuth))
                .andExpect(status().isNotFound());
        assertThat(probe.captured()).isEmpty();

        // Rolled-back subscription publishes NO TaskWatcherSubscribedEvent.
        AuthenticatedActor principal = () -> watcherB;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            watcherService.subscribe(task);
            status.setRollbackOnly();
        });
        SecurityContextHolder.clearContext();
        assertThat(probe.captured()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_watchers WHERE task_id = ?",
                Long.class, task)).isZero();

        // Archived task and archived board reject subscribe/unsubscribe (409) and emit no event.
        jdbc.update("UPDATE tasks SET is_archived = true, archived_at = CURRENT_TIMESTAMP WHERE id = ?", task);
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authA))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ARCHIVED"));
        jdbc.update("UPDATE tasks SET is_archived = false, archived_at = NULL WHERE id = ?", task);
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", board);
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authA))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
        jdbc.update("UPDATE boards SET is_archived = false WHERE id = ?", board);
        assertThat(probe.captured()).isEmpty();

        // 100-watcher cap: seed 100 distinct watchers, 101st fails with 409 WATCHER_LIMIT_REACHED.
        for (int index = 0; index < 100; index++) {
            jdbc.update("INSERT INTO task_watchers(task_id, user_id, created_at) VALUES (?, ?, CURRENT_TIMESTAMP)",
                    task, UUID.randomUUID());
        }
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", authA))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WATCHER_LIMIT_REACHED"));
        assertThat(probe.captured()).isEmpty();

        // Rate limiting on watcher mutations returns 429 with Retry-After.
        UUID burstUser = insertUser("burst");
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, burstUser);
        String burstAuth = bearer(burstUser);
        UUID freshTask = insertTask(todoColumn, "Throttle target", null, 1);
        for (int attempt = 0; attempt < 15; attempt++) {
            mvc.perform(post("/api/v1/tasks/{taskId}/watchers", freshTask).header("Authorization", burstAuth))
                    .andExpect(status().is2xxSuccessful());
        }
        mvc.perform(delete("/api/v1/tasks/{taskId}/watchers", freshTask).header("Authorization", burstAuth))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_watchers WHERE task_id = ? AND user_id = ?",
                Long.class, freshTask, burstUser)).isEqualTo(1L);
    }

    @Test
    void deliversStatusCommentPrCiAndRiskAlertsToWatchersWithoutSelfLoopsOrStaleMembers() throws Exception {
        // Both actorA (who will perform mutations!) and watcherB watch the task assigned to assigneeC.
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", bearer(actorA)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", bearer(watcherB)))
                .andExpect(status().isCreated());

        // 1. Actor A moves the task -> watcherB & assigneeC each get 1 task.status_changed alert; actorA gets 0!
        mvc.perform(patch("/api/v1/tasks/{taskId}/move", task)
                        .header("Authorization", bearer(actorA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("columnId", doneColumn.toString(), "position", 0))))
                .andExpect(status().isOk());

        assertThat(notificationCount(watcherB, EventTypes.TASK_STATUS_CHANGED)).isEqualTo(1L);
        assertThat(notificationCount(assigneeC, EventTypes.TASK_STATUS_CHANGED)).isEqualTo(1L);
        assertThat(notificationCount(actorA, EventTypes.TASK_STATUS_CHANGED)).isZero();

        // 2. Actor A posts a comment mentioning mentionedM (who also watches the task!).
        mvc.perform(post("/api/v1/tasks/{taskId}/watchers", task).header("Authorization", bearer(mentionedM)))
                .andExpect(status().isCreated());
        String commentBody = "Please check @mentioned";
        int mentionStart = commentBody.indexOf("@mentioned");
        int mentionEnd = mentionStart + "@mentioned".length();
        mvc.perform(post("/api/v1/tasks/{taskId}/comments", task)
                        .header("Authorization", bearer(actorA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "content", commentBody,
                                "mentions", List.of(Map.of(
                                        "userId", mentionedM.toString(),
                                        "start", mentionStart,
                                        "end", mentionEnd))))))
                .andExpect(status().isCreated());

        // Mention takes precedence for mentionedM (1 mention, 0 generic comment).
        assertThat(notificationCount(mentionedM, "task.comment_mentioned")).isEqualTo(1L);
        assertThat(notificationCount(mentionedM, EventTypes.TASK_COMMENTED)).isZero();
        // Assignee C and pure watcher B each get 1 task.commented alert.
        assertThat(notificationCount(assigneeC, EventTypes.TASK_COMMENTED)).isEqualTo(1L);
        assertThat(notificationCount(watcherB, EventTypes.TASK_COMMENTED)).isEqualTo(1L);
        // Actor A (also watching!) gets 0 notifications.
        assertThat(notificationCount(actorA, EventTypes.TASK_COMMENTED)).isZero();
        assertThat(notificationCount(actorA, "task.comment_mentioned")).isZero();

        // 3. Git PR opened, CI failure summarized, and Deadline risk alerts reach watchers too (and skip removed member!).
        jdbc.update("DELETE FROM workspace_members WHERE workspace_id = ? AND user_id = ?", workspace, mentionedM);

        eventPublisher.publishEvent(new GitPrOpenedEvent(
                task, "https://github.com/devflow/web/pull/99", "devflow/web", actorA, Instant.now()));
        eventPublisher.publishEvent(new CiFailureSummarizedEvent("pipe-99", "Build failed", task));
        eventPublisher.publishEvent(new RiskDeadlineFlaggedEvent(
                task, null, "Due soon", RiskDeadlineFlaggedEvent.Severity.HIGH));

        // watcherB & assigneeC receive PR, CI, and risk alerts.
        assertThat(notificationCount(watcherB, EventTypes.GIT_PR_OPENED)).isEqualTo(1L);
        assertThat(notificationCount(assigneeC, EventTypes.GIT_PR_OPENED)).isEqualTo(1L);
        assertThat(notificationCount(actorA, EventTypes.GIT_PR_OPENED)).isZero();
        assertThat(notificationCount(watcherB, EventTypes.CI_FAILURE_SUMMARIZED)).isEqualTo(1L);
        assertThat(notificationCount(watcherB, EventTypes.RISK_DEADLINE_FLAGGED)).isEqualTo(1L);
        // Former member mentionedM receives ZERO new alerts after workspace removal!
        assertThat(notificationCount(mentionedM, EventTypes.GIT_PR_OPENED)).isZero();
        assertThat(notificationCount(mentionedM, EventTypes.CI_FAILURE_SUMMARIZED)).isZero();
        assertThat(notificationCount(mentionedM, EventTypes.RISK_DEADLINE_FLAGGED)).isZero();
    }

    private UUID insertUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at)
                VALUES (?, ?, 'hash', ?, 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, prefix + "-" + id + "@devflow.test", prefix);
        return id;
    }

    private UUID insertTask(UUID colId, String title, UUID assigneeId, int position) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, assignee_id, version, is_archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'MEDIUM', ?, 0, false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, colId, title, position, assigneeId);
        jdbc.update("UPDATE tasks SET task_number = ? WHERE id = ?", position + 1, id);
        return id;
    }

    private long notificationCount(UUID recipientId, String type) {
        return deliveredNotifications.stream()
                .filter(entry -> entry.recipientId().equals(recipientId)
                        && type.equals(entry.notification().type())
                        && task.equals(entry.notification().referenceId()))
                .count();
    }

    private String bearer(UUID userId) {
        return "Bearer " + tokens.generateAccessToken(userId, "user-" + userId + "@devflow.test");
    }
}
