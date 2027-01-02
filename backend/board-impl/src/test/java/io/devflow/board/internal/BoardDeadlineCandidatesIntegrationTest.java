package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskLinkEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.devflow.board.internal.repository.TaskRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-037 (design D1): {@link BoardApi#findOpenAssignedTasksDueBetween} returns the AI scan's candidates in one
 * indexed query against the production schema.
 */
@DataJpaTest
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TestBoardApplication.class)
@Import(BoardService.class)
class BoardDeadlineCandidatesIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private static final Instant FROM = NOW.minus(Duration.ofDays(3));
    private static final Instant TO = NOW.plus(Duration.ofDays(7));
    private static final UUID WORKSPACE_ONE = UUID.fromString("10000000-0000-0000-0000-0000000000a1");
    private static final UUID WORKSPACE_TWO = UUID.fromString("10000000-0000-0000-0000-0000000000a2");
    private static final UUID ASSIGNEE = UUID.fromString("20000000-0000-0000-0000-0000000000b1");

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
    @Autowired private TaskLinkRepository links;

    private ColumnEntity todo;
    private ColumnEntity review;
    private ColumnEntity done;
    private ColumnEntity otherWorkspaceTodo;
    private ColumnEntity archivedTodo;

    @BeforeEach
    void setUp() {
        BoardEntity board = boards.saveAndFlush(new BoardEntity(WORKSPACE_ONE, "Board one"));
        todo = columns.saveAndFlush(new ColumnEntity(board, "To Do", 0, StatusCategory.TODO));
        review = columns.saveAndFlush(new ColumnEntity(board, "Review", 1, StatusCategory.IN_REVIEW));
        done = columns.saveAndFlush(new ColumnEntity(board, "Done", 2, StatusCategory.DONE));
        BoardEntity other = boards.saveAndFlush(new BoardEntity(WORKSPACE_TWO, "Board two"));
        otherWorkspaceTodo = columns.saveAndFlush(new ColumnEntity(other, "To Do", 0, StatusCategory.TODO));
        BoardEntity archived = new BoardEntity(WORKSPACE_ONE, "Archived board");
        archived.setArchived(true);
        archived = boards.saveAndFlush(archived);
        archivedTodo = columns.saveAndFlush(new ColumnEntity(archived, "To Do", 0, StatusCategory.TODO));
    }

    @Test
    void returnsOnlyOpenAssignedTasksInsideTheRange() {
        TaskEntity inRange = task(todo, ASSIGNEE, NOW.plus(Duration.ofHours(20)));
        TaskEntity overdue = task(review, ASSIGNEE, NOW.minus(Duration.ofHours(2)));
        task(todo, null, NOW.plus(Duration.ofHours(10)));            // unassigned
        task(todo, ASSIGNEE, null);                                  // no due date
        task(done, ASSIGNEE, NOW.plus(Duration.ofHours(5)));         // DONE column
        task(todo, ASSIGNEE, NOW.plus(Duration.ofDays(30)));         // after the range
        task(todo, ASSIGNEE, NOW.minus(Duration.ofDays(10)));        // before the range
        task(archivedTodo, ASSIGNEE, NOW.plus(Duration.ofHours(6))); // archived board
        TaskEntity deleted = task(todo, ASSIGNEE, NOW.plus(Duration.ofHours(7)));
        todo.removeTask(deleted);
        tasks.delete(deleted);
        tasks.flush();

        List<TaskDeadlineCandidate> result = boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 100);

        assertThat(result).extracting(TaskDeadlineCandidate::taskId)
                .containsExactly(overdue.getId(), inRange.getId());
        assertThat(result.get(0)).isEqualTo(new TaskDeadlineCandidate(overdue.getId(), WORKSPACE_ONE, ASSIGNEE,
                overdue.getDueDate(), ColumnStatusCategory.IN_REVIEW, TaskPriority.MEDIUM, null, false));
        assertThat(result.get(1).statusCategory()).isEqualTo(ColumnStatusCategory.TODO);
    }

    @Test
    void carriesPriorityPointsAndWhetherAnUnfinishedTaskBlocks() {
        TaskEntity blocked = task(review, ASSIGNEE, NOW.plus(Duration.ofHours(1)));
        blocked.setPriority(io.devflow.board.internal.entity.TaskPriority.URGENT);
        blocked.setStoryPoints(8);
        TaskEntity free = task(review, ASSIGNEE, NOW.plus(Duration.ofHours(2)));
        TaskEntity archived = task(todo, null, null);
        archived.archive(NOW, null);
        tasks.saveAllAndFlush(List.of(blocked, archived));
        block(task(todo, null, null), blocked);
        block(task(todo, null, null), blocked);
        block(task(done, null, null), free);
        block(archived, free);

        assertThat(boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 10)).containsExactly(
                new TaskDeadlineCandidate(blocked.getId(), WORKSPACE_ONE, ASSIGNEE, blocked.getDueDate(),
                        ColumnStatusCategory.IN_REVIEW, TaskPriority.URGENT, 8, true),
                new TaskDeadlineCandidate(free.getId(), WORKSPACE_ONE, ASSIGNEE, free.getDueDate(),
                        ColumnStatusCategory.IN_REVIEW, TaskPriority.MEDIUM, null, false));
    }

    @Test
    void findsOnlyTheOpenTasksOfTheWorkspaceForADigest() {
        TaskEntity open = task(review, ASSIGNEE, NOW);
        TaskEntity finished = task(done, ASSIGNEE, NOW);
        TaskEntity onArchivedBoard = task(archivedTodo, ASSIGNEE, NOW);
        Set<UUID> ids = Set.of(open.getId(), finished.getId(), onArchivedBoard.getId());

        assertThat(boardApi.findOpenTaskDeadlines(WORKSPACE_ONE, ids)).singleElement().satisfies(task -> {
            assertThat(task.taskId()).isEqualTo(open.getId());
            assertThat(task.dueAt()).isEqualTo(NOW);
            assertThat(task.assigneeIds()).containsExactly(ASSIGNEE);
            assertThat(task.watcherIds()).isEmpty();
        });
        assertThat(boardApi.findOpenTaskDeadlines(UUID.randomUUID(), ids)).isEmpty();
    }

    private void block(TaskEntity blocker, TaskEntity blocked) {
        links.saveAndFlush(new TaskLinkEntity(
                blocked.getColumn().getBoard().getId(), blocker.getId(), blocked.getId(), null, NOW));
    }

    @Test
    void includesBothBoundsOfTheRange() {
        TaskEntity atFrom = task(todo, ASSIGNEE, FROM);
        TaskEntity atTo = task(todo, ASSIGNEE, TO);

        assertThat(boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 10)).extracting(TaskDeadlineCandidate::taskId)
                .containsExactly(atFrom.getId(), atTo.getId());
    }

    @Test
    void ordersByDueDateAndRespectsTheLimit() {
        TaskEntity third = task(todo, ASSIGNEE, NOW.plus(Duration.ofDays(3)));
        TaskEntity first = task(todo, ASSIGNEE, NOW.plus(Duration.ofHours(1)));
        TaskEntity second = task(review, ASSIGNEE, NOW.plus(Duration.ofDays(1)));

        assertThat(boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 2)).extracting(TaskDeadlineCandidate::taskId)
                .containsExactly(first.getId(), second.getId());
        assertThat(boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 10)).extracting(TaskDeadlineCandidate::taskId)
                .containsExactly(first.getId(), second.getId(), third.getId());
    }

    @Test
    void includesOtherWorkspacesWithTheirOwnWorkspaceId() {
        TaskEntity mine = task(todo, ASSIGNEE, NOW.plus(Duration.ofHours(3)));
        TaskEntity theirs = task(otherWorkspaceTodo, ASSIGNEE, NOW.plus(Duration.ofHours(4)));

        assertThat(boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 10))
                .extracting(TaskDeadlineCandidate::taskId, TaskDeadlineCandidate::workspaceId)
                .containsExactly(tuple(mine.getId(), WORKSPACE_ONE), tuple(theirs.getId(), WORKSPACE_TWO));
    }

    @Test
    void rejectsAnInvalidRangeOrLimit() {
        assertThatThrownBy(() -> boardApi.findOpenAssignedTasksDueBetween(TO, FROM, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> boardApi.findOpenAssignedTasksDueBetween(FROM, TO, 5001))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> boardApi.findOpenAssignedTasksDueBetween(null, TO, 10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private TaskEntity task(ColumnEntity column, UUID assignee, Instant dueDate) {
        TaskEntity task = new TaskEntity(column, "Task", 0);
        task.setAssigneeId(assignee);
        task.setDueDate(dueDate);
        return tasks.saveAndFlush(task);
    }
}
