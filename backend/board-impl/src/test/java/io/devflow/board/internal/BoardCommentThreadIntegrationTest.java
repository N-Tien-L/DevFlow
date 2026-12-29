package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.common.event.DeletedUser;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * PG17 integration tests for {@link BoardApi#findTaskCommentThread(UUID, UUID, int)} (T-073 task 2.1):
 * workspace isolation, 200-comment cap + total count + truncated flag, deterministic {@code createdAt DESC, id DESC}
 * tie-breaking, batch {@link AuthApi#findUsers} display-name lookup, deleted-user mapping, and fail-open fallback.
 */
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TestBoardApplication.class)
@Import(BoardService.class)
class BoardCommentThreadIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private static final UUID WORKSPACE_ONE = UUID.fromString("11000000-0000-0000-0000-000000000001");
    private static final UUID WORKSPACE_TWO = UUID.fromString("11000000-0000-0000-0000-000000000002");
    private static final UUID AUTHOR_ALICE = UUID.fromString("21000000-0000-0000-0000-000000000001");
    private static final UUID AUTHOR_BOB = UUID.fromString("21000000-0000-0000-0000-000000000002");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.flyway.locations", () -> "filesystem:"
                + System.getProperty("devflow.test.migration-location"));
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.open-in-view", () -> false);
    }

    @Autowired private BoardApi boardApi;
    @Autowired private BoardRepository boards;
    @Autowired private ColumnRepository columns;
    @Autowired private TaskRepository tasks;
    @Autowired private CommentRepository comments;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TestEntityManager entityManager;

    @MockitoBean private AuthApi authApi;

    private BoardEntity boardOne;
    private ColumnEntity inProgress;

    @BeforeEach
    void setUp() {
        reset(authApi);
        when(authApi.findUsers(any())).thenReturn(Map.of(
                AUTHOR_ALICE, new UserSummary(AUTHOR_ALICE, "alice@devflow.local", "Alice Tran"),
                AUTHOR_BOB, new UserSummary(AUTHOR_BOB, "bob@devflow.local", "Bob Le")));
        boardOne = boards.saveAndFlush(new BoardEntity(WORKSPACE_ONE, "Core Board"));
        inProgress = columns.saveAndFlush(new ColumnEntity(boardOne, "In Progress", 0, StatusCategory.IN_PROGRESS));
    }

    @Test
    void enforcesWorkspaceIsolationAndUnknownTaskReturnsEmpty() {
        TaskEntity task = createTask(inProgress, "Private card", "Internal details");
        comments.saveAndFlush(new CommentEntity(task, AUTHOR_ALICE, "Secret comment"));

        assertThat(boardApi.findTaskCommentThread(WORKSPACE_TWO, task.getId(), 50)).isEmpty();
        assertThat(boardApi.findTaskCommentThread(WORKSPACE_ONE, UUID.randomUUID(), 50)).isEmpty();
    }

    @Test
    void capsAtTwoHundredCommentsAndOrdersDeterministicallyByCreatedAtDescIdDesc() {
        TaskEntity task = createTask(inProgress, "Long thread card", "Needs summary");
        Instant base = Instant.parse("2026-12-01T00:00:00Z");

        // Insert 205 comments; the last 3 share the exact same created_at to test deterministic id DESC tie-breaking.
        List<UUID> tieIds = new ArrayList<>();
        for (int i = 0; i < 205; i++) {
            UUID author = (i % 3 == 0) ? DeletedUser.ID : (i % 2 == 0 ? AUTHOR_ALICE : AUTHOR_BOB);
            CommentEntity saved = comments.saveAndFlush(new CommentEntity(task, author, "Comment #" + i));
            Instant ts = i >= 202 ? base.plusSeconds(500) : base.plusSeconds(i);
            jdbc.update("UPDATE task_comments SET created_at = ? WHERE id = ?", Timestamp.from(ts), saved.getId());
            if (i >= 202) {
                tieIds.add(saved.getId());
            }
        }
        entityManager.clear();

        TaskCommentThread thread = boardApi.findTaskCommentThread(WORKSPACE_ONE, task.getId(), 500).orElseThrow();

        assertThat(thread.taskId()).isEqualTo(task.getId());
        assertThat(thread.workspaceId()).isEqualTo(WORKSPACE_ONE);
        assertThat(thread.boardId()).isEqualTo(boardOne.getId());
        assertThat(thread.title()).isEqualTo("Long thread card");
        assertThat(thread.description()).isEqualTo("Needs summary");
        assertThat(thread.status()).isEqualTo("IN_PROGRESS");
        assertThat(thread.active()).isTrue();
        assertThat(thread.totalCommentCount()).isEqualTo(205);
        assertThat(thread.truncated()).isTrue();
        assertThat(thread.comments()).hasSize(TaskCommentThread.MAX_COMMENTS);

        List<UUID> expectedTopThree = tieIds.stream()
                .sorted(Comparator.comparing(UUID::toString).reversed())
                .toList();
        assertThat(thread.comments().subList(0, 3))
                .extracting(TaskCommentExcerpt::id)
                .containsExactlyElementsOf(expectedTopThree);
        // Oldest 5 comments (#0..#4) were truncated; #5 is the oldest included comment.
        assertThat(thread.comments().get(199).content()).isEqualTo("Comment #5");

        // Single batch AuthApi lookup (excluding DeletedUser.ID) and no email leakage.
        verify(authApi, times(1)).findUsers(Set.of(AUTHOR_ALICE, AUTHOR_BOB));
        assertThat(thread.comments())
                .extracting(TaskCommentExcerpt::authorDisplayName)
                .contains("Alice Tran", "Bob Le", DeletedUser.DISPLAY_NAME)
                .noneMatch(name -> name.contains("@"));
    }

    @Test
    void returnsActiveFalseWithoutLoadingCommentsForArchivedTaskAndFailsOpenWhenAuthThrowsOnActiveTask() {
        TaskEntity archivedTask = createTask(inProgress, "Archived card", "Old");
        archivedTask.archive(Instant.parse("2026-12-10T00:00:00Z"), AUTHOR_ALICE);
        tasks.saveAndFlush(archivedTask);
        comments.saveAndFlush(new CommentEntity(archivedTask, AUTHOR_ALICE, "Before archive"));

        TaskEntity activeTask = createTask(inProgress, "Active card", "Current");
        comments.saveAndFlush(new CommentEntity(activeTask, AUTHOR_ALICE, "Live comment"));
        comments.saveAndFlush(new CommentEntity(activeTask, DeletedUser.ID, "From deleted user"));

        when(authApi.findUsers(any())).thenThrow(new RuntimeException("Auth DB hiccup"));
        entityManager.clear();

        TaskCommentThread archivedThread = boardApi.findTaskCommentThread(WORKSPACE_ONE, archivedTask.getId(), 20)
                .orElseThrow();
        assertThat(archivedThread.active()).isFalse();
        assertThat(archivedThread.totalCommentCount()).isZero();
        assertThat(archivedThread.truncated()).isFalse();
        assertThat(archivedThread.comments()).isEmpty();

        TaskCommentThread activeThread = boardApi.findTaskCommentThread(WORKSPACE_ONE, activeTask.getId(), 20)
                .orElseThrow();
        assertThat(activeThread.active()).isTrue();
        assertThat(activeThread.totalCommentCount()).isEqualTo(2);
        assertThat(activeThread.comments())
                .extracting(TaskCommentExcerpt::authorDisplayName)
                .containsExactlyInAnyOrder("Thành viên", DeletedUser.DISPLAY_NAME);
    }

    private TaskEntity createTask(ColumnEntity column, String title, String description) {
        TaskEntity task = new TaskEntity(column, title, 0);
        task.setDescription(description);
        return tasks.saveAndFlush(task);
    }
}
