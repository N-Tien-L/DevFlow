package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.devflow.board.api.PlannedTasksRequest;
import io.devflow.board.api.PlannedTasksResponse;
import io.devflow.board.api.TaskPriority;
import io.devflow.common.event.TaskCreatedEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** A reviewed plan on PostgreSQL 17: all of its tasks or none, and only once. */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TestBoardApplication.class)
@Import({
        PlannedTasksService.class, TaskManagementService.class, SprintService.class, TaskChecklistService.class,
        BoardDraftSaveService.class, BoardAuditService.class, TaskEventPublisher.class, BoardRateLimiter.class,
        TaskMoveExecutor.class, BacklogTaskAssembler.class, TaskLabelReader.class, TaskAssigneeReader.class,
        TaskLinkReader.class, TaskChecklistReader.class, TaskAttachmentReader.class, BoardTaskMutationMetrics.class,
        TaskChecklistMetrics.class, PlannedTasksIntegrationTest.TestConfig.class
})
class PlannedTasksIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID MEMBER = UUID.randomUUID();
    private static final Instant DUE = Instant.parse("2027-02-01T09:00:00Z");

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

    static class TestConfig {
        @Bean
        ObjectMapper objectMapper() {
            return JsonMapper.builder().findAndAddModules().build();
        }

        @Bean
        CommittedTasks committedTasks() {
            return new CommittedTasks();
        }
    }

    /** Sees an event only after its transaction has committed. */
    static class CommittedTasks {
        final List<UUID> ids = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        public void onTaskCreated(TaskCreatedEvent event) {
            ids.add(event.taskId());
        }
    }

    @Autowired private PlannedTasksService service;
    @Autowired private BoardDraftSaveService draftSaveService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private CommittedTasks committed;

    @MockitoBean private AuthenticatedActorProvider actorProvider;
    @MockitoBean private WorkspaceMembershipPermissionService permissionService;
    @MockitoBean private BoardAutomationEngine automationEngine;
    @MockitoBean private BoardRealtimePublisher realtimePublisher;

    private UUID board;
    private UUID column;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM boards");
        jdbc.update("DELETE FROM board_audit_events");
        committed.ids.clear();
        when(actorProvider.requireUserId()).thenReturn(ACTOR);
        when(permissionService.isMember(ACTOR, WORKSPACE)).thenReturn(true);
        when(permissionService.isMember(MEMBER, WORKSPACE)).thenReturn(true);
        board = board(WORKSPACE);
        column = column(board);
    }

    @Test
    void createsTheTasksInOrderWithChecklistSprintAndOnlyTheGivenPoints() {
        UUID sprint = sprint(board, "PLANNED");
        var request = plan(column,
                new PlannedTasksRequest.Task("  VNPay   checkout ", "Pay by **QR**", TaskPriority.HIGH, MEMBER, DUE,
                        sprint, 5, List.of("Create the order", " Check the  signature ")),
                new PlannedTasksRequest.Task("Refunds", "", null, null, null, null, null, null));

        PlannedTasksResponse response = service.create(board, request);

        assertThat(response.replayed()).isFalse();
        assertThat(response.tasks()).extracting(PlannedTasksResponse.Task::title)
                .containsExactly("VNPay checkout", "Refunds");
        assertThat(response.tasks()).extracting(PlannedTasksResponse.Task::key).doesNotContainNull()
                .doesNotHaveDuplicates();
        UUID first = response.tasks().get(0).id();
        UUID second = response.tasks().get(1).id();
        assertThat(task(first)).containsEntry("description", "Pay by **QR**").containsEntry("priority", "HIGH")
                .containsEntry("assignee_id", MEMBER).containsEntry("sprint_id", sprint)
                .containsEntry("story_points", 5).containsEntry("position", 0);
        assertThat(jdbc.queryForObject("SELECT due_date FROM tasks WHERE id = ?", java.sql.Timestamp.class, first)
                .toInstant()).isEqualTo(DUE);
        assertThat(task(second)).containsEntry("description", null).containsEntry("priority", "MEDIUM")
                .containsEntry("assignee_id", null).containsEntry("sprint_id", null)
                .containsEntry("story_points", null).containsEntry("position", 1);
        assertThat(jdbc.queryForList("SELECT title FROM task_checklist_items WHERE task_id = ? ORDER BY position",
                String.class, first)).containsExactly("Create the order", "Check the signature");
        assertThat(count("task_checklist_items")).isEqualTo(2);
        assertThat(committed.ids).containsExactly(first, second);
    }

    @Test
    void theSamePlanReturnsItsTasksWithoutTheDeletedOnes() {
        var request = plan(column, task("One"), task("Two"), task("Three"));
        var created = service.create(board, request);
        jdbc.update("DELETE FROM tasks WHERE id = ?", created.tasks().get(1).id());

        // Only spaces differ, and an absent priority means MEDIUM.
        var again = service.create(board, new PlannedTasksRequest(request.planId(), column, List.of(task(" One "),
                new PlannedTasksRequest.Task("Two", "  ", TaskPriority.MEDIUM, null, null, null, null, List.of()),
                task("Three"))));

        assertThat(again.replayed()).isTrue();
        assertThat(again.tasks()).containsExactly(created.tasks().get(0), created.tasks().get(2));
        assertThat(count("tasks")).isEqualTo(2);
        assertThat(committed.ids).hasSize(3);
    }

    /** A client that got no answer repeats the plan later. A refusal would make it create the tasks again. */
    @Test
    void aStoredPlanIsAnsweredWhateverHasChangedSince() {
        UUID sprint = sprint(board, "PLANNED");
        var request = plan(column, new PlannedTasksRequest.Task("One", null, null, MEMBER, null, sprint, null, null));
        var created = service.create(board, request);
        UUID other = column(board);

        when(permissionService.isMember(MEMBER, WORKSPACE)).thenReturn(false);
        assertReplayed(request, created);
        jdbc.update("UPDATE sprints SET status = 'COMPLETED' WHERE id = ?", sprint);
        assertReplayed(request, created);
        jdbc.update("DELETE FROM sprints WHERE id = ?", sprint);
        assertReplayed(request, created);
        jdbc.update("UPDATE tasks SET column_id = ?", other);
        jdbc.update("DELETE FROM columns WHERE id = ?", column);
        assertReplayed(request, created);
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", board);
        assertReplayed(request, created);

        // Only the membership of the actor still counts.
        when(permissionService.isMember(ACTOR, WORKSPACE)).thenReturn(false);
        refuses(board, request, HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
        assertThat(count("tasks")).isEqualTo(1);
    }

    private void assertReplayed(PlannedTasksRequest request, PlannedTasksResponse created) {
        assertThat(service.create(board, request)).isEqualTo(new PlannedTasksResponse(true, created.tasks()));
    }

    @Test
    void theSamePlanWithOtherContentIsAConflict() {
        var request = plan(column, task("One"));
        service.create(board, request);

        refuses(board, new PlannedTasksRequest(request.planId(), column, List.of(task("Other"))),
                HttpStatus.CONFLICT, "PLAN_CONFLICT");
        refuses(board, new PlannedTasksRequest(request.planId(), column(board), request.tasks()),
                HttpStatus.CONFLICT, "PLAN_CONFLICT");

        assertThat(count("tasks")).isEqualTo(1);
    }

    @Test
    void aPlanIdBelongsToItsActorAndBoard() {
        var request = plan(column, task("One"));
        service.create(board, request);
        when(actorProvider.requireUserId()).thenReturn(MEMBER);

        assertThat(service.create(board, request).replayed()).isFalse();
        UUID otherBoard = board(WORKSPACE);
        assertThat(service.create(otherBoard, new PlannedTasksRequest(request.planId(), column(otherBoard),
                request.tasks())).replayed()).isFalse();

        assertThat(count("tasks")).isEqualTo(3);
    }

    @Test
    void twoIdenticalRequestsAtTheSameTimeCreateTheTasksOnce() throws Exception {
        var request = plan(column, task("One"), task("Two"));
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(4)) {
            List<Future<PlannedTasksResponse>> calls = new ArrayList<>();
            for (int caller = 0; caller < 4; caller++) {
                calls.add(executor.submit(() -> {
                    start.await();
                    return service.create(board, request);
                }));
            }
            start.countDown();
            List<PlannedTasksResponse> answers = new ArrayList<>();
            for (var call : calls) answers.add(call.get(20, TimeUnit.SECONDS));

            assertThat(answers).filteredOn(answer -> !answer.replayed()).hasSize(1);
            assertThat(answers).extracting(PlannedTasksResponse::tasks).containsOnly(answers.get(0).tasks());
        }
        assertThat(count("tasks")).isEqualTo(2);
        assertThat(count("board_plan_receipts")).isEqualTo(1);
    }

    @Test
    void oneRefusedTaskCreatesNoneAndIsNamed() {
        UUID foreignSprint = sprint(board(WORKSPACE), "PLANNED");
        var good = new PlannedTasksRequest.Task("Good", null, null, MEMBER, null, sprint(board, "ACTIVE"), null,
                List.of("Step"));

        assertRefusedAtSecond(good, new PlannedTasksRequest.Task("\u200B", null, null, null, null, null, null, null),
                HttpStatus.BAD_REQUEST, "FIELD_REQUIRED");
        assertRefusedAtSecond(good, new PlannedTasksRequest.Task("Bad", null, null, UUID.randomUUID(), null, null,
                null, null), HttpStatus.BAD_REQUEST, "INVALID_ASSIGNEE");
        assertRefusedAtSecond(good, new PlannedTasksRequest.Task("Bad", null, null, null, null, null, 4, null),
                HttpStatus.BAD_REQUEST, "INVALID_STORY_POINTS");
        assertRefusedAtSecond(good, new PlannedTasksRequest.Task("Bad", null, null, null, null, foreignSprint, null,
                null), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
        assertRefusedAtSecond(good, new PlannedTasksRequest.Task("Bad", null, null, null, null,
                sprint(board, "COMPLETED"), null, null), HttpStatus.CONFLICT, "INVALID_SPRINT_STATE");
        assertRefusedAtSecond(good, new PlannedTasksRequest.Task("Bad", null, null, null, null, null, null,
                List.of("Fine", "\u200B")), HttpStatus.BAD_REQUEST, "CHECKLIST_TITLE_REQUIRED");
    }

    @Test
    void aForeignWorkspaceAForeignColumnAndAnArchivedBoardAreRefused() {
        UUID foreignBoard = board(FOREIGN_WORKSPACE);
        refuses(foreignBoard, plan(column(foreignBoard), task("One")), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
        refuses(UUID.randomUUID(), plan(column, task("One")), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
        // A column of another board, even one that the actor may use.
        refuses(board, plan(column(board(WORKSPACE)), task("One")), HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND");
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", board);
        refuses(board, plan(column, task("One")), HttpStatus.CONFLICT, "BOARD_ARCHIVED");
        assertThat(count("tasks")).isZero();
        assertThat(count("board_plan_receipts")).isZero();
    }

    @Test
    void theReceiptPurgeRemovesPlansAfterADay() {
        var old = plan(column, task("Old"));
        var recent = plan(column, task("Recent"));
        service.create(board, old);
        service.create(board, recent);
        jdbc.update("UPDATE board_plan_receipts SET created_at = now() - interval '25 hours' WHERE plan_id = ?",
                old.planId());
        jdbc.update("UPDATE board_plan_receipts SET created_at = now() - interval '23 hours' WHERE plan_id = ?",
                recent.planId());

        assertThat(draftSaveService.purgeExpiredReceipts()).isEqualTo(1);

        assertThat(jdbc.queryForList("SELECT plan_id FROM board_plan_receipts", UUID.class))
                .containsExactly(recent.planId());
    }

    private void assertRefusedAtSecond(PlannedTasksRequest.Task good, PlannedTasksRequest.Task bad, HttpStatus status,
            String code) {
        refuses(board, plan(column, good, bad), status, code).hasMessageStartingWith("tasks[1]: ");
        for (String table : List.of("tasks", "task_checklist_items", "task_status_transitions", "board_audit_events",
                "board_plan_receipts")) {
            assertThat(count(table)).as(table).isZero();
        }
        assertThat(committed.ids).isEmpty();
    }

    private org.assertj.core.api.AbstractThrowableAssert<?, ? extends Throwable> refuses(UUID boardId,
            PlannedTasksRequest request, HttpStatus status, String code) {
        return assertThatThrownBy(() -> service.create(boardId, request))
                .isInstanceOfSatisfying(BoardApiException.class, refused -> {
                    assertThat(refused.code()).isEqualTo(code);
                    assertThat(refused.status()).isEqualTo(status);
                });
    }

    private static PlannedTasksRequest plan(UUID column, PlannedTasksRequest.Task... tasks) {
        return new PlannedTasksRequest(UUID.randomUUID(), column, List.of(tasks));
    }

    private static PlannedTasksRequest.Task task(String title) {
        return new PlannedTasksRequest.Task(title, null, null, null, null, null, null, null);
    }

    private UUID board(UUID workspace) {
        return jdbc.queryForObject("INSERT INTO boards (workspace_id, name) VALUES (?, 'Board') RETURNING id",
                UUID.class, workspace);
    }

    private UUID column(UUID boardId) {
        return jdbc.queryForObject("""
                INSERT INTO columns (board_id, name, position, status_category)
                SELECT ?, 'Column ' || count(*), count(*), 'TODO' FROM columns WHERE board_id = ? RETURNING id
                """, UUID.class, boardId, boardId);
    }

    private UUID sprint(UUID boardId, String status) {
        return jdbc.queryForObject("""
                INSERT INTO sprints (board_id, name, status, start_date, end_date, created_by)
                VALUES (?, 'Sprint', ?, '2027-01-01', '2027-01-15', ?) RETURNING id
                """, UUID.class, boardId, status, ACTOR);
    }

    private Map<String, Object> task(UUID id) {
        return jdbc.queryForMap("SELECT * FROM tasks WHERE id = ?", id);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }
}
