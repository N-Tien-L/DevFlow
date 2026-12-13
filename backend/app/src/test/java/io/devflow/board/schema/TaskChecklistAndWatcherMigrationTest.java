package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.EventTypes;
import io.devflow.common.event.TaskStatusChangedEvent;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-065: Verifies PostgreSQL 17 schema migration, constraints, indexes, cascade deletes,
 * and GDPR user cleanup for task_checklist_items and task_watchers.
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
class TaskChecklistAndWatcherMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t065_schema")
            .withUsername("devflow")
            .withPassword("devflow_t065");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AccountCleanupProcessor accountCleanupProcessor;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Test
    void enforcesChecklistAndWatcherConstraintsIndexesAndCascadeDeletes() {
        UUID workspaceId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID boardId = insertBoard(workspaceId);
        UUID columnId = insertColumn(boardId);
        UUID taskId = insertTask(columnId, "Checklist target");

        // Checklist constraints: negative position and blank title rejected.
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO task_checklist_items(task_id, title, position, created_by) VALUES (?, 'Negative', -1, ?)",
                taskId, userA));
        assertSqlState("23514", () -> jdbc.update(
                "INSERT INTO task_checklist_items(task_id, title, position, created_by) VALUES (?, '   ', 0, ?)",
                taskId, userA));

        UUID itemSecond = jdbc.queryForObject(
                "INSERT INTO task_checklist_items(task_id, title, position, created_by) VALUES (?, 'Second', 1, ?) RETURNING id",
                UUID.class, taskId, userA);
        UUID itemFirst = jdbc.queryForObject(
                "INSERT INTO task_checklist_items(task_id, title, is_completed, position, created_by) VALUES (?, 'First', true, 0, ?) RETURNING id",
                UUID.class, taskId, userB);

        // Default is_completed = false and position ordering.
        assertThat(jdbc.queryForObject("SELECT is_completed FROM task_checklist_items WHERE id = ?",
                Boolean.class, itemSecond)).isFalse();
        List<UUID> orderedIds = jdbc.queryForList(
                "SELECT id FROM task_checklist_items WHERE task_id = ? ORDER BY position ASC, id ASC",
                UUID.class, taskId);
        assertThat(orderedIds).containsExactly(itemFirst, itemSecond);

        // Watcher composite PK prevents duplicate subscriptions.
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, userA);
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, userB);
        assertSqlState("23505", () -> jdbc.update(
                "INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, userA));

        // Verify required indexes exist.
        List<String> checklistIndexes = jdbc.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE tablename = 'task_checklist_items'", String.class);
        assertThat(checklistIndexes).anyMatch(def -> def.contains("(task_id, \"position\")")
                || def.contains("(task_id, position)"));
        List<String> watcherIndexes = jdbc.queryForList(
                "SELECT indexdef FROM pg_indexes WHERE tablename = 'task_watchers'", String.class);
        assertThat(watcherIndexes).anyMatch(def -> def.contains("(user_id)"));

        // Deleting the task cascades to checklist items and watchers.
        jdbc.update("DELETE FROM tasks WHERE id = ?", taskId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_checklist_items WHERE task_id = ?",
                Long.class, taskId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM task_watchers WHERE task_id = ?",
                Long.class, taskId)).isZero();
    }

    @Test
    void gdprUserCleanupDeletesWatchersAndAnonymizesChecklistCreators() {
        UUID workspaceId = UUID.randomUUID();
        UUID deletedUser = UUID.randomUUID();
        UUID survivingUser = UUID.randomUUID();
        UUID boardId = insertBoard(workspaceId);
        UUID columnId = insertColumn(boardId);
        UUID taskId = insertTask(columnId, "GDPR task");

        UUID deletedUserItem = jdbc.queryForObject(
                "INSERT INTO task_checklist_items(task_id, title, position, created_by) VALUES (?, 'By deleted', 0, ?) RETURNING id",
                UUID.class, taskId, deletedUser);
        UUID survivingUserItem = jdbc.queryForObject(
                "INSERT INTO task_checklist_items(task_id, title, position, created_by) VALUES (?, 'By survivor', 1, ?) RETURNING id",
                UUID.class, taskId, survivingUser);
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, deletedUser);
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, survivingUser);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);

        // Deleted user's watcher removed, survivor's watcher preserved.
        assertThat(jdbc.queryForList("SELECT user_id FROM task_watchers WHERE task_id = ?", UUID.class, taskId))
                .containsExactly(survivingUser);
        // Deleted user's checklist creator anonymized to DeletedUser.ID, item title & survivor intact.
        assertThat(jdbc.queryForObject("SELECT created_by FROM task_checklist_items WHERE id = ?",
                UUID.class, deletedUserItem)).isEqualTo(DeletedUser.ID);
        assertThat(jdbc.queryForObject("SELECT title FROM task_checklist_items WHERE id = ?",
                String.class, deletedUserItem)).isEqualTo("By deleted");
        assertThat(jdbc.queryForObject("SELECT created_by FROM task_checklist_items WHERE id = ?",
                UUID.class, survivingUserItem)).isEqualTo(survivingUser);

        // Idempotent re-run leaves state intact.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);
        assertThat(jdbc.queryForList("SELECT user_id FROM task_watchers WHERE task_id = ?", UUID.class, taskId))
                .containsExactly(survivingUser);
    }

    @Test
    void deliversDeduplicatedWatcherNotificationOnRealPostgresWithOnConflictProtection() {
        UUID actorId = insertAuthUser("pg-actor");
        UUID watcherId = insertAuthUser("pg-watcher");
        UUID assigneeId = insertAuthUser("pg-assignee");
        UUID workspaceId = jdbc.queryForObject(
                "INSERT INTO workspaces(name, slug, owner_id) VALUES ('PG Watcher WS', ?, ?) RETURNING id",
                UUID.class, "pg-watch-" + UUID.randomUUID(), actorId);
        for (UUID member : List.of(actorId, watcherId, assigneeId)) {
            jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                    workspaceId, member);
        }
        UUID boardId = insertBoard(workspaceId);
        UUID todoCol = insertColumn(boardId);
        UUID doneCol = jdbc.queryForObject(
                "INSERT INTO columns(board_id, name, position, status_category) VALUES (?, 'Done', 1, 'DONE') RETURNING id",
                UUID.class, boardId);
        UUID taskId = jdbc.queryForObject(
                "INSERT INTO tasks(column_id, title, position, assignee_id) VALUES (?, 'PG Watched', 0, ?) RETURNING id",
                UUID.class, todoCol, assigneeId);
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, watcherId);
        jdbc.update("INSERT INTO task_watchers(task_id, user_id) VALUES (?, ?)", taskId, actorId);

        TaskStatusChangedEvent event = new TaskStatusChangedEvent(
                taskId, "To Do", "Done", TaskStatusChangedEvent.StatusChangeCause.MANUAL,
                boardId, workspaceId, todoCol, doneCol, "TODO", "DONE",
                UUID.randomUUID(), UUID.randomUUID(), actorId, Instant.now());

        // Publish twice to verify real PostgreSQL ON CONFLICT (event_id, recipient_id) DO NOTHING deduplication.
        eventPublisher.publishEvent(event);
        eventPublisher.publishEvent(event);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_id = ? AND event_id = ? AND type = ?",
                Long.class, watcherId, event.eventId(), EventTypes.TASK_STATUS_CHANGED)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_id = ? AND event_id = ? AND type = ?",
                Long.class, assigneeId, event.eventId(), EventTypes.TASK_STATUS_CHANGED)).isEqualTo(1L);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_id = ? AND event_id = ?",
                Long.class, actorId, event.eventId())).isZero();
    }

    private UUID insertAuthUser(String prefix) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name) VALUES (?, ?, 'x', ?)",
                id, prefix + "-" + id + "@devflow.test", prefix);
        return id;
    }

    private UUID insertBoard(UUID workspaceId) {
        return jdbc.queryForObject(
                "INSERT INTO boards(workspace_id, name) VALUES (?, 'T-065 schema board') RETURNING id",
                UUID.class, workspaceId);
    }

    private UUID insertColumn(UUID boardId) {
        return jdbc.queryForObject(
                "INSERT INTO columns(board_id, name, position, status_category) VALUES (?, 'To Do', 0, 'TODO') RETURNING id",
                UUID.class, boardId);
    }

    private UUID insertTask(UUID columnId, String title) {
        return jdbc.queryForObject(
                "INSERT INTO tasks(column_id, title, position) VALUES (?, ?, 0) RETURNING id",
                UUID.class, columnId, title);
    }

    private static void assertSqlState(String expectedState, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(error -> assertThat(findSqlState(error)).isEqualTo(expectedState));
    }

    private static String findSqlState(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof SQLException sqlException && sqlException.getSQLState() != null) {
                return sqlException.getSQLState();
            }
            cause = cause.getCause();
        }
        return null;
    }
}
