package io.devflow.board.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.board.api.CommentReactionEmoji;
import io.devflow.board.internal.AccountCleanupProcessor;
import io.devflow.board.internal.entity.AccountCleanupKind;
import io.devflow.board.internal.repository.CommentReactionAggregateRow;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
 * T-077 PostgreSQL 17 schema migration tests verifying {@code task_comment_reactions} constraints,
 * allowlisted emoji check, unique constraint, cascade deletes, indexes, Hibernate schema validation,
 * and GDPR cleanup in {@link AccountCleanupProcessor}.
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
class TaskCommentReactionsMigrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_t077_schema")
            .withUsername("devflow")
            .withPassword("devflow_t077");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private AccountCleanupProcessor accountCleanupProcessor;
    @Autowired private TaskCommentReactionRepository reactionRepository;
    @Autowired private PlatformTransactionManager transactionManager;

    @Test
    void enforcesEmojiAllowlistUniquenessIndexesAndCascadeDeletes() {
        UUID workspaceId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        UUID boardA = insertBoard(workspaceId, "Reactions Board A");
        UUID boardB = insertBoard(workspaceId, "Reactions Board B");
        UUID colA = insertColumn(boardA, "To Do");
        UUID colB = insertColumn(boardB, "To Do");
        UUID taskA1 = insertTask(colA, "Task A1", 0);
        UUID taskA2 = insertTask(colA, "Task A2", 1);
        UUID taskB1 = insertTask(colB, "Task B1", 0);
        UUID commentA1 = insertComment(taskA1, userA, "First comment");
        UUID commentA2 = insertComment(taskA2, userA, "Second comment");
        UUID commentB1 = insertComment(taskB1, userA, "Board B comment");

        // All 6 allowlisted emojis persist with default created_at.
        List<String> allowlist = List.of("THUMBS_UP", "HEART", "LAUGH", "HOORAY", "ROCKET", "EYES");
        for (String emoji : allowlist) {
            UUID reactionId = jdbc.queryForObject("""
                    INSERT INTO task_comment_reactions(comment_id, user_id, emoji)
                    VALUES (?, ?, ?) RETURNING id
                    """, UUID.class, commentA1, userA, emoji);
            assertThat(reactionId).isNotNull();
            assertThat(jdbc.queryForObject(
                    "SELECT created_at FROM task_comment_reactions WHERE id = ?", Object.class, reactionId))
                    .isNotNull();
        }

        // Duplicate (comment_id, user_id, emoji) rejected (23505), while another user can add the same emoji.
        assertSqlState("23505", () -> jdbc.update("""
                INSERT INTO task_comment_reactions(comment_id, user_id, emoji)
                VALUES (?, ?, 'THUMBS_UP')
                """, commentA1, userA));
        jdbc.update("""
                INSERT INTO task_comment_reactions(comment_id, user_id, emoji)
                VALUES (?, ?, 'THUMBS_UP')
                """, commentA1, userB);

        // Verify Hibernate 6 JPQL SUM(CASE ...) projection coerces PostgreSQL NUMERIC cleanly into long counts.
        List<CommentReactionAggregateRow> aggregatesForA = reactionRepository.aggregateByCommentIds(
                List.of(commentA1, commentA2), userA);
        assertThat(aggregatesForA).hasSize(6);
        assertThat(aggregatesForA)
                .filteredOn(row -> row.emoji() == CommentReactionEmoji.THUMBS_UP)
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.commentId()).isEqualTo(commentA1);
                    assertThat(row.count()).isEqualTo(2L);
                    assertThat(row.viewerCount()).isEqualTo(1L);
                });
        assertThat(aggregatesForA)
                .filteredOn(row -> row.emoji() == CommentReactionEmoji.HEART)
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.count()).isEqualTo(1L);
                    assertThat(row.viewerCount()).isEqualTo(1L);
                });

        List<CommentReactionAggregateRow> aggregatesForB = reactionRepository.aggregateByCommentIds(
                List.of(commentA1), userB);
        assertThat(aggregatesForB)
                .filteredOn(row -> row.emoji() == CommentReactionEmoji.THUMBS_UP)
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.count()).isEqualTo(2L);
                    assertThat(row.viewerCount()).isEqualTo(1L);
                });
        assertThat(aggregatesForB)
                .filteredOn(row -> row.emoji() == CommentReactionEmoji.HEART)
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.count()).isEqualTo(1L);
                    assertThat(row.viewerCount()).isEqualTo(0L);
                });

        // Unlisted or lowercase emoji rejected by CHECK constraint (23514).
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_comment_reactions(comment_id, user_id, emoji)
                VALUES (?, ?, 'FIRE')
                """, commentA1, userB));
        assertSqlState("23514", () -> jdbc.update("""
                INSERT INTO task_comment_reactions(comment_id, user_id, emoji)
                VALUES (?, ?, 'thumbs_up')
                """, commentA1, userB));

        // Missing parent comment rejected by FK constraint (23503).
        assertSqlState("23503", () -> jdbc.update("""
                INSERT INTO task_comment_reactions(comment_id, user_id, emoji)
                VALUES (?, ?, 'HEART')
                """, UUID.randomUUID(), userA));

        // Expected indexes exist.
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'task_comment_reactions'",
                String.class);
        assertThat(indexes).contains(
                "uq_task_comment_reaction",
                "idx_task_comment_reactions_comment_emoji",
                "idx_task_comment_reactions_user");

        // Deleting a comment cascades its reactions.
        jdbc.update("DELETE FROM task_comments WHERE id = ?", commentA1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, commentA1)).isZero();

        // Deleting a task cascades reactions on its comments.
        jdbc.update("INSERT INTO task_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, 'ROCKET')",
                commentA2, userA);
        jdbc.update("DELETE FROM tasks WHERE id = ?", taskA2);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, commentA2)).isZero();

        // Deleting a board cascades reactions on its comments without affecting other boards.
        UUID commentA3 = insertComment(insertTask(colA, "Task A3", 2), userA, "Board cascade comment");
        jdbc.update("INSERT INTO task_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, 'EYES')",
                commentA3, userA);
        jdbc.update("INSERT INTO task_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, 'HEART')",
                commentB1, userA);
        jdbc.update("DELETE FROM boards WHERE id = ?", boardA);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, commentA3)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, commentB1))
                .isEqualTo(1L);
    }

    @Test
    void gdprUserCleanupDeletesUserReactionsAndWorkspaceCleanupRemovesBoardReactions() {
        UUID workspaceId = UUID.randomUUID();
        UUID deletedUser = UUID.randomUUID();
        UUID survivingUser = UUID.randomUUID();
        UUID boardId = insertBoard(workspaceId, "GDPR Reactions Board");
        UUID colId = insertColumn(boardId, "To Do");
        UUID taskId = insertTask(colId, "GDPR Task", 0);
        UUID commentId = insertComment(taskId, survivingUser, "Discuss GDPR");

        jdbc.update("INSERT INTO task_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, 'THUMBS_UP')",
                commentId, deletedUser);
        jdbc.update("INSERT INTO task_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, 'HEART')",
                commentId, deletedUser);
        jdbc.update("INSERT INTO task_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, 'THUMBS_UP')",
                commentId, survivingUser);

        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.USER, deletedUser, deletedUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.USER, deletedUser);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE user_id = ?", Long.class, deletedUser)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ? AND user_id = ?",
                Long.class, commentId, survivingUser)).isEqualTo(1L);

        // Workspace deletion removes board and all remaining reactions cleanly.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                accountCleanupProcessor.enqueue(AccountCleanupKind.WORKSPACE, workspaceId, survivingUser));
        accountCleanupProcessor.runNow(AccountCleanupKind.WORKSPACE, workspaceId);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM task_comment_reactions WHERE comment_id = ?", Long.class, commentId)).isZero();
    }

    private UUID insertBoard(UUID workspaceId, String name) {
        return jdbc.queryForObject(
                "INSERT INTO boards(workspace_id, name) VALUES (?, ?) RETURNING id",
                UUID.class, workspaceId, name);
    }

    private UUID insertColumn(UUID boardId, String name) {
        return jdbc.queryForObject(
                "INSERT INTO columns(board_id, name, position, status_category) VALUES (?, ?, 0, 'TODO') RETURNING id",
                UUID.class, boardId, name);
    }

    private UUID insertTask(UUID columnId, String title, int position) {
        return jdbc.queryForObject(
                "INSERT INTO tasks(column_id, title, position) VALUES (?, ?, ?) RETURNING id",
                UUID.class, columnId, title, position);
    }

    private UUID insertComment(UUID taskId, UUID authorId, String content) {
        return jdbc.queryForObject(
                "INSERT INTO task_comments(task_id, author_id, content) VALUES (?, ?, ?) RETURNING id",
                UUID.class, taskId, authorId, content);
    }

    private static void assertSqlState(String expectedState, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DataIntegrityViolationException.class)
                .satisfies(error -> assertThat(findSqlState(error)).isEqualTo(expectedState));
    }

    private static String findSqlState(Throwable error) {
        Throwable cause = error;
        while (cause != null) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                return sql.getSQLState();
            }
            cause = cause.getCause();
        }
        return null;
    }
}
