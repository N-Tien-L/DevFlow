package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.ColumnResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateBoardFromDraftRequest;
import io.devflow.board.api.DraftColumnInput;
import io.devflow.board.api.DraftTaskInput;
import io.devflow.board.internal.entity.BoardAuditEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptId;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskStatusTransitionEntity;
import io.devflow.board.internal.repository.BoardAuditRepository;
import io.devflow.board.internal.repository.BoardDraftSaveReceiptRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.devflow.common.event.TaskCreatedEvent;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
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
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * PG17 transactional integration tests for {@link BoardDraftSaveService} (T-073 tasks 2.3 &amp; 2.4):
 * atomic creation of board/columns/tasks/transitions/ranks/audits/events, full rollback on injected mid-transaction
 * failure, idempotent replay (200), payload mismatch conflict (409), concurrent identical &amp; conflicting retries,
 * expired receipt replacement, and bounded expired receipt purge.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = TestBoardApplication.class)
@Import({
        BoardDraftSaveService.class,
        BoardAuditService.class,
        TaskEventPublisher.class,
        BoardRateLimiter.class,
        BoardDraftSaveIntegrationTest.TestConfig.class
})
class BoardDraftSaveIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow");

    private static final UUID WORKSPACE_ID = UUID.fromString("30000000-0000-0000-0000-000000000001");
    private static final UUID ACTOR_ID = UUID.fromString("40000000-0000-0000-0000-000000000001");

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
        registry.add("devflow.board.rate-limit.capacity", () -> "500");
        registry.add("devflow.board.rate-limit.refill-seconds", () -> "60");
    }

    static class TestConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        EventRecorder eventRecorder() {
            return new EventRecorder();
        }
    }

    static class EventRecorder {
        final List<TaskCreatedEvent> createdEvents = new CopyOnWriteArrayList<>();

        @EventListener
        void onTaskCreated(TaskCreatedEvent event) {
            createdEvents.add(event);
        }

        void clear() {
            createdEvents.clear();
        }
    }

    @Autowired private BoardDraftSaveService draftSaveService;
    @Autowired private BoardRepository boardRepository;
    @Autowired private ColumnRepository columnRepository;
    @Autowired private TaskRepository taskRepository;
    @MockitoSpyBean private TaskStatusTransitionRepository transitionRepository;
    @Autowired private BoardAuditRepository auditRepository;
    @Autowired private BoardDraftSaveReceiptRepository receiptRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EventRecorder eventRecorder;

    @MockitoBean private AuthenticatedActorProvider actorProvider;
    @MockitoBean private WorkspaceMembershipPermissionService permissionService;

    @BeforeEach
    void setUp() {
        reset(transitionRepository);
        jdbc.update("DELETE FROM board_draft_save_receipts");
        jdbc.update("DELETE FROM task_status_transitions");
        jdbc.update("DELETE FROM board_audit_events");
        jdbc.update("DELETE FROM boards");
        eventRecorder.clear();
        when(actorProvider.requireUserId()).thenReturn(ACTOR_ID);
        when(permissionService.isMember(ACTOR_ID, WORKSPACE_ID)).thenReturn(true);
    }

    @Test
    void createsBoardColumnsTasksTransitionsBacklogRanksAuditsAndAfterCommitEventsAtomically() {
        UUID key = UUID.randomUUID();
        CreateBoardFromDraftRequest request = sampleDraft();

        BoardDraftSaveService.Result result =
                draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), request);

        assertThat(result.replayed()).isFalse();
        UUID boardId = result.board().id();
        assertThat(result.board().workspaceId()).isEqualTo(WORKSPACE_ID);
        assertThat(result.board().name()).isEqualTo("Mobile App v1");
        assertThat(result.board().columns())
                .extracting(ColumnResponse::name, ColumnResponse::position, ColumnResponse::statusCategory)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Backlog", 0, ColumnStatusCategory.TODO),
                        org.assertj.core.groups.Tuple.tuple("In Progress", 1, ColumnStatusCategory.IN_PROGRESS),
                        org.assertj.core.groups.Tuple.tuple("Done", 2, ColumnStatusCategory.DONE));

        List<ColumnEntity> dbColumns = columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId);
        assertThat(dbColumns).hasSize(3);

        List<TaskEntity> col0Tasks = taskRepository.findByColumn_IdOrderByPositionAscIdAsc(dbColumns.get(0).getId());
        List<TaskEntity> col1Tasks = taskRepository.findByColumn_IdOrderByPositionAscIdAsc(dbColumns.get(1).getId());
        assertThat(col0Tasks).extracting(TaskEntity::getTitle, TaskEntity::getPosition, TaskEntity::getBacklogRank)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Design auth flow", 0, "000010"),
                        org.assertj.core.groups.Tuple.tuple("Add dark theme", 1, "000030"));
        assertThat(col1Tasks).extracting(TaskEntity::getTitle, TaskEntity::getPosition, TaskEntity::getBacklogRank)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Build API client", 0, "000020"));

        List<TaskStatusTransitionEntity> transitions = transitionRepository.findAll();
        assertThat(transitions).hasSize(3);
        assertThat(transitions).allSatisfy(t -> {
            assertThat(t.getBoardId()).isEqualTo(boardId);
            assertThat(t.getFromCategory()).isNull();
            assertThat(t.getOccurredAt()).isNotNull();
        });
        assertThat(transitions).extracting(TaskStatusTransitionEntity::getToCategory)
                .containsExactlyInAnyOrder(StatusCategory.TODO, StatusCategory.IN_PROGRESS, StatusCategory.TODO);

        List<BoardAuditEntity> audits = auditRepository.findAll();
        assertThat(audits).extracting(BoardAuditEntity::getResourceType)
                .containsExactlyInAnyOrder("BOARD", "COLUMN", "COLUMN", "COLUMN", "TASK", "TASK", "TASK");

        assertThat(eventRecorder.createdEvents).hasSize(3);
        assertThat(receiptRepository.findById(new BoardDraftSaveReceiptId(WORKSPACE_ID, ACTOR_ID, key))).isPresent();
    }

    @Test
    void rollsBackEverythingCleanlyOnInjectedMidTransactionFailure() {
        UUID key = UUID.randomUUID();
        doThrow(new RuntimeException("Simulated transition persistence failure"))
                .when(transitionRepository).saveAndFlush(any(TaskStatusTransitionEntity.class));

        assertThatThrownBy(() -> draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), sampleDraft()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Simulated transition persistence failure");

        assertThat(boardRepository.count()).isZero();
        assertThat(columnRepository.count()).isZero();
        assertThat(taskRepository.count()).isZero();
        assertThat(transitionRepository.count()).isZero();
        assertThat(auditRepository.count()).isZero();
        assertThat(receiptRepository.count()).isZero();
        assertThat(eventRecorder.createdEvents).isEmpty();
    }

    @Test
    void replaysIdempotentSaveAndRejectsPayloadMismatchWith409AndReplacesExpiredReceipt() {
        UUID key = UUID.randomUUID();
        CreateBoardFromDraftRequest draft = sampleDraft();

        BoardDraftSaveService.Result first = draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), draft);
        BoardDraftSaveService.Result replay = draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), draft);

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.board().id()).isEqualTo(first.board().id());
        assertThat(boardRepository.count()).isEqualTo(1L);

        CreateBoardFromDraftRequest altered = new CreateBoardFromDraftRequest(
                "Altered Name", draft.columns(), draft.tasks());
        assertThatThrownBy(() -> draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), altered))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException api = (BoardApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.code()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
                });
        assertThat(boardRepository.count()).isEqualTo(1L);

        // Expire the receipt and confirm reusing the key now creates a new board and replaces the receipt.
        jdbc.update(
                "UPDATE board_draft_save_receipts SET expires_at = ? WHERE idempotency_key = ?",
                java.sql.Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)),
                key);
        BoardDraftSaveService.Result afterExpiry =
                draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), altered);
        assertThat(afterExpiry.replayed()).isFalse();
        assertThat(afterExpiry.board().id()).isNotEqualTo(first.board().id());
        assertThat(afterExpiry.board().name()).isEqualTo("Altered Name");
        assertThat(boardRepository.count()).isEqualTo(2L);
    }

    @Test
    void concurrentIdenticalRetriesCreateExactlyOneBoardOnPostgres() throws Exception {
        UUID key = UUID.randomUUID();
        CreateBoardFromDraftRequest draft = sampleDraft();
        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<BoardDraftSaveService.Result>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), draft);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<BoardDraftSaveService.Result> results = new ArrayList<>();
            for (Future<BoardDraftSaveService.Result> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }

            assertThat(boardRepository.count()).isEqualTo(1L);
            assertThat(results).extracting(r -> r.board().id()).containsOnly(results.get(0).board().id());
            assertThat(results.stream().filter(r -> !r.replayed()).count()).isEqualTo(1L);
            assertThat(results.stream().filter(BoardDraftSaveService.Result::replayed).count()).isEqualTo(threads - 1);
            assertThat(eventRecorder.createdEvents).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentConflictingPayloadsOnSameKeyCreateOneBoardAndReturn409ToLoser() throws Exception {
        UUID key = UUID.randomUUID();
        CreateBoardFromDraftRequest draftA = sampleDraft();
        CreateBoardFromDraftRequest draftB = new CreateBoardFromDraftRequest(
                "Conflicting Draft", draftA.columns(), draftA.tasks());
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> f1 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    return draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), draftA);
                } catch (BoardApiException conflict) {
                    return conflict;
                }
            });
            Future<Object> f2 = pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                try {
                    return draftSaveService.createBoardFromDraft(WORKSPACE_ID, key.toString(), draftB);
                } catch (BoardApiException conflict) {
                    return conflict;
                }
            });
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Object> outcomes = List.of(f1.get(15, TimeUnit.SECONDS), f2.get(15, TimeUnit.SECONDS));
            long createdCount = outcomes.stream()
                    .filter(BoardDraftSaveService.Result.class::isInstance)
                    .map(BoardDraftSaveService.Result.class::cast)
                    .filter(r -> !r.replayed())
                    .count();
            long conflictCount = outcomes.stream()
                    .filter(BoardApiException.class::isInstance)
                    .map(BoardApiException.class::cast)
                    .filter(ex -> ex.status() == HttpStatus.CONFLICT && "IDEMPOTENCY_KEY_CONFLICT".equals(ex.code()))
                    .count();

            assertThat(createdCount).isEqualTo(1L);
            assertThat(conflictCount).isEqualTo(1L);
            assertThat(boardRepository.count()).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void purgesOnlyExpiredReceiptsInBoundedBatches() {
        UUID expiredKey = UUID.randomUUID();
        UUID activeKey = UUID.randomUUID();
        BoardDraftSaveService.Result b1 = draftSaveService.createBoardFromDraft(WORKSPACE_ID, expiredKey.toString(), sampleDraft());
        BoardDraftSaveService.Result b2 = draftSaveService.createBoardFromDraft(WORKSPACE_ID, activeKey.toString(), sampleDraft());

        jdbc.update(
                "UPDATE board_draft_save_receipts SET expires_at = ? WHERE idempotency_key = ?",
                java.sql.Timestamp.from(Instant.now().minus(5, ChronoUnit.MINUTES)),
                expiredKey);

        int purged = draftSaveService.purgeExpiredReceipts();

        assertThat(purged).isEqualTo(1);
        assertThat(receiptRepository.findById(new BoardDraftSaveReceiptId(WORKSPACE_ID, ACTOR_ID, expiredKey))).isEmpty();
        assertThat(receiptRepository.findById(new BoardDraftSaveReceiptId(WORKSPACE_ID, ACTOR_ID, activeKey)))
                .isPresent()
                .get()
                .extracting(BoardDraftSaveReceiptEntity::getBoardId)
                .isEqualTo(b2.board().id());
        assertThat(boardRepository.findById(b1.board().id())).isPresent();
    }

    private static CreateBoardFromDraftRequest sampleDraft() {
        return new CreateBoardFromDraftRequest(
                "Mobile App v1",
                List.of(
                        new DraftColumnInput("Backlog", ColumnStatusCategory.TODO),
                        new DraftColumnInput("In Progress", ColumnStatusCategory.IN_PROGRESS),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(
                        new DraftTaskInput(0, "Design auth flow", "OAuth + JWT"),
                        new DraftTaskInput(1, "Build API client", "Retryable fetch"),
                        new DraftTaskInput(0, "Add dark theme", null)));
    }
}
