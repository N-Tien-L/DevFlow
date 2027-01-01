package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateBoardFromDraftRequest;
import io.devflow.board.api.DraftColumnInput;
import io.devflow.board.api.DraftTaskInput;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptId;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.repository.BoardDraftSaveReceiptRepository;
import io.devflow.board.internal.repository.BoardPlanReceiptRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

/** Unit tests for {@link BoardDraftSaveService} validation, fingerprinting, rate limiting, and race handling. */
class BoardDraftSaveServiceUnitTest {

    private static final UUID WORKSPACE_ID = UUID.fromString("10000000-0000-0000-0000-000000000031");
    private static final UUID ACTOR_ID = UUID.fromString("20000000-0000-0000-0000-000000000031");
    private static final Instant NOW = Instant.parse("2026-12-16T11:00:00Z");

    private BoardRepository boardRepository;
    private ColumnRepository columnRepository;
    private TaskRepository taskRepository;
    private TaskStatusTransitionRepository transitionRepository;
    private TaskChecklistItemRepository checklistItemRepository;
    private BoardDraftSaveReceiptRepository receiptRepository;
    private AuthenticatedActorProvider actorProvider;
    private WorkspaceMembershipPermissionService permissionService;
    private BoardRateLimiter rateLimiter;
    private BoardAuditService auditService;
    private TaskEventPublisher taskEventPublisher;
    private BoardDraftSaveService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        boardRepository = mock(BoardRepository.class);
        columnRepository = mock(ColumnRepository.class);
        taskRepository = mock(TaskRepository.class);
        transitionRepository = mock(TaskStatusTransitionRepository.class);
        checklistItemRepository = mock(TaskChecklistItemRepository.class);
        receiptRepository = mock(BoardDraftSaveReceiptRepository.class);
        actorProvider = mock(AuthenticatedActorProvider.class);
        permissionService = mock(WorkspaceMembershipPermissionService.class);
        rateLimiter = new BoardRateLimiter(10, 60);
        auditService = mock(BoardAuditService.class);
        taskEventPublisher = mock(TaskEventPublisher.class);

        when(actorProvider.requireUserId()).thenReturn(ACTOR_ID);
        when(permissionService.isMember(ACTOR_ID, WORKSPACE_ID)).thenReturn(true);

        ObjectProvider<Clock> clockProvider = mock(ObjectProvider.class);
        when(clockProvider.getIfAvailable(any())).thenReturn(Clock.fixed(NOW, ZoneOffset.UTC));

        PlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {}

            @Override
            protected void doCommit(DefaultTransactionStatus status) {}

            @Override
            protected void doRollback(DefaultTransactionStatus status) {}
        };

        service = new BoardDraftSaveService(
                boardRepository, columnRepository, taskRepository, transitionRepository, checklistItemRepository,
                receiptRepository,
                mock(BoardPlanReceiptRepository.class),
                actorProvider, permissionService, rateLimiter, auditService, taskEventPublisher,
                txManager, clockProvider, null);
    }

    @Test
    void parsesCanonicalUuidAndRejectsMalformedIdempotencyKey() {
        UUID key = UUID.randomUUID();
        assertThat(BoardDraftSaveService.parseOptionalIdempotencyKey(null)).isNull();
        assertThat(BoardDraftSaveService.parseOptionalIdempotencyKey("  " + key + "  ")).isEqualTo(key);

        for (String invalid : List.of("", "   ", "not-a-uuid", "1-2-3-4-5")) {
            assertThatThrownBy(() -> BoardDraftSaveService.parseOptionalIdempotencyKey(invalid))
                    .isInstanceOf(BoardApiException.class)
                    .satisfies(ex -> {
                        BoardApiException api = (BoardApiException) ex;
                        assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                        assertThat(api.code()).isEqualTo("VALIDATION_ERROR");
                    });
        }
    }

    @Test
    void keepsTextAsTypedAndRejectsDuplicateColumnsOutOfRangeIndexAndInvisibleText() {
        CreateBoardFromDraftRequest cleanable = new CreateBoardFromDraftRequest(
                "  R&D   <Release> Board  ",
                List.of(
                        new DraftColumnInput(" Backlog ", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(
                        new DraftTaskInput(0, " Ship List<String> ", "<script>alert(1)</script>\r\nDetails "),
                        new DraftTaskInput(1, "Verify", "   \u200B  ")));
        BoardDraftSaveService.NormalizedDraft normalized = BoardDraftSaveService.validateAndSanitize(cleanable);
        assertThat(normalized.name()).isEqualTo("R&D <Release> Board");
        assertThat(normalized.columns()).extracting(BoardDraftSaveService.NormalizedColumn::name)
                .containsExactly("Backlog", "Done");
        assertThat(normalized.tasks().get(0).title()).isEqualTo("Ship List<String>");
        assertThat(normalized.tasks().get(0).description()).isEqualTo("<script>alert(1)</script>\nDetails");
        assertThat(normalized.tasks().get(1).description()).isNull();

        // Duplicate case-insensitive trimmed column names.
        CreateBoardFromDraftRequest duplicateCols = new CreateBoardFromDraftRequest(
                "Board",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("  to do  ", ColumnStatusCategory.IN_PROGRESS)),
                List.of(new DraftTaskInput(0, "Task", null)));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(duplicateCols));

        // Out-of-range columnIndex.
        CreateBoardFromDraftRequest badIndex = new CreateBoardFromDraftRequest(
                "Board",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(new DraftTaskInput(2, "Task", null)));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(badIndex));

        // Invisible board name.
        CreateBoardFromDraftRequest invisibleName = new CreateBoardFromDraftRequest(
                " \u00A0\u200B",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(new DraftTaskInput(0, "Task", null)));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(invisibleName));

        // Too many columns / tasks / over-long fields.
        CreateBoardFromDraftRequest tooLongDesc = new CreateBoardFromDraftRequest(
                "Board",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(new DraftTaskInput(0, "Task", "a".repeat(1001))));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(tooLongDesc));
    }

    @Test
    void computesCanonicalSixtyFourHexFingerprintSensitiveToAllFields() {
        CreateBoardFromDraftRequest base = validRequest();
        CreateBoardFromDraftRequest sameAfterTrim = new CreateBoardFromDraftRequest(
                "  " + base.name() + "  ", base.columns(), base.tasks());
        CreateBoardFromDraftRequest alteredCategory = new CreateBoardFromDraftRequest(
                base.name(),
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.IN_PROGRESS),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                base.tasks());
        CreateBoardFromDraftRequest alteredTask = new CreateBoardFromDraftRequest(
                base.name(),
                base.columns(),
                List.of(new DraftTaskInput(0, "Different title", "Desc")));

        String fpBase = BoardDraftSaveService.computeFingerprint(BoardDraftSaveService.validateAndSanitize(base));
        String fpTrim = BoardDraftSaveService.computeFingerprint(BoardDraftSaveService.validateAndSanitize(sameAfterTrim));
        String fpCategory = BoardDraftSaveService.computeFingerprint(BoardDraftSaveService.validateAndSanitize(alteredCategory));
        String fpTask = BoardDraftSaveService.computeFingerprint(BoardDraftSaveService.validateAndSanitize(alteredTask));

        assertThat(fpBase).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(fpBase).isEqualTo(fpTrim);
        assertThat(fpBase).isNotEqualTo(fpCategory);
        assertThat(fpBase).isNotEqualTo(fpTask);
    }

    @Test
    void enforcesMembershipAndBoardRateLimiter() {
        when(permissionService.isMember(ACTOR_ID, WORKSPACE_ID)).thenReturn(false);
        assertThatThrownBy(() -> service.createBoardFromDraft(WORKSPACE_ID, null, validRequest()))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(boardRepository, never()).saveAndFlush(any());

        // Exhaust a 1-token rate limiter.
        BoardRateLimiter tightLimiter = new BoardRateLimiter(1, 60);
        tightLimiter.check(ACTOR_ID);
        BoardDraftSaveService limitedService = new BoardDraftSaveService(
                boardRepository, columnRepository, taskRepository, transitionRepository, checklistItemRepository,
                receiptRepository,
                mock(BoardPlanReceiptRepository.class),
                actorProvider, permissionService, tightLimiter, auditService, taskEventPublisher,
                new AbstractPlatformTransactionManager() {
                    @Override protected Object doGetTransaction() { return new Object(); }
                    @Override protected void doBegin(Object t, TransactionDefinition d) {}
                    @Override protected void doCommit(DefaultTransactionStatus s) {}
                    @Override protected void doRollback(DefaultTransactionStatus s) {}
                }, null, null);
        when(permissionService.isMember(ACTOR_ID, WORKSPACE_ID)).thenReturn(true);

        assertThatThrownBy(() -> limitedService.createBoardFromDraft(WORKSPACE_ID, null, validRequest()))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException api = (BoardApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(api.retryAfterSeconds()).isPositive();
                });
    }

    @Test
    void handlesConcurrentDataIntegrityViolationByReplayingOrThrowingConflict() {
        UUID key = UUID.randomUUID();
        UUID existingBoardId = UUID.randomUUID();
        CreateBoardFromDraftRequest request = validRequest();
        String expectedFp = BoardDraftSaveService.computeFingerprint(BoardDraftSaveService.validateAndSanitize(request));

        BoardEntity existingBoard = new BoardEntity(WORKSPACE_ID, request.name());
        setField(existingBoard, "id", existingBoardId);
        ColumnEntity col = new ColumnEntity(existingBoard, "To Do", 0, StatusCategory.TODO);
        setField(col, "id", UUID.randomUUID());

        BoardDraftSaveReceiptId receiptId = new BoardDraftSaveReceiptId(WORKSPACE_ID, ACTOR_ID, key);
        BoardDraftSaveReceiptEntity committedReceipt = new BoardDraftSaveReceiptEntity(
                receiptId, expectedFp, existingBoardId, NOW, NOW.plus(BoardDraftSaveService.RECEIPT_TTL));

        when(receiptRepository.findById(receiptId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(committedReceipt));
        when(boardRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("pk conflict"));
        when(boardRepository.findById(existingBoardId)).thenReturn(Optional.of(existingBoard));
        when(columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(existingBoardId)).thenReturn(List.of(col));

        BoardDraftSaveService.Result replay = service.createBoardFromDraft(WORKSPACE_ID, key.toString(), request);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.board().id()).isEqualTo(existingBoardId);

        // Concurrent conflict with a different fingerprint throws 409 IDEMPOTENCY_KEY_CONFLICT.
        BoardDraftSaveReceiptEntity differentReceipt = new BoardDraftSaveReceiptEntity(
                receiptId, "f".repeat(64), existingBoardId, NOW, NOW.plus(BoardDraftSaveService.RECEIPT_TTL));
        when(receiptRepository.findById(receiptId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(differentReceipt));

        assertThatThrownBy(() -> service.createBoardFromDraft(WORKSPACE_ID, key.toString(), request))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException api = (BoardApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(api.code()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
                });
    }

    @Test
    void acceptsOptionalPriorityAndChecklistAndRejectsInvalidChecklistItems() {
        CreateBoardFromDraftRequest rich = new CreateBoardFromDraftRequest(
                "Draft Board",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(new DraftTaskInput(0, "Write API", "Desc", TaskPriority.HIGH, List.of(" One ", "Two"))));
        BoardDraftSaveService.NormalizedDraft normalized = BoardDraftSaveService.validateAndSanitize(rich);
        assertThat(normalized.tasks().get(0).priority()).isEqualTo(TaskPriority.HIGH);
        assertThat(normalized.tasks().get(0).checklist()).containsExactly("One", "Two");

        CreateBoardFromDraftRequest legacy = new CreateBoardFromDraftRequest(
                "Draft Board",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(new DraftTaskInput(0, "Write API", "Desc")));
        BoardDraftSaveService.NormalizedDraft normalizedLegacy = BoardDraftSaveService.validateAndSanitize(legacy);
        assertThat(normalizedLegacy.tasks().get(0).priority()).isNull();
        assertThat(normalizedLegacy.tasks().get(0).checklist()).isEmpty();

        List<DraftColumnInput> twoColumns = List.of(
                new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                new DraftColumnInput("Done", ColumnStatusCategory.DONE));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(new CreateBoardFromDraftRequest(
                "Draft Board", twoColumns,
                List.of(new DraftTaskInput(0, "Write API", null, null, List.of("ok", "  \u00A0\u200B "))))));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(new CreateBoardFromDraftRequest(
                "Draft Board", twoColumns,
                List.of(new DraftTaskInput(0, "Write API", null, null, List.of("x".repeat(201)))))));
        assertValidationError(() -> BoardDraftSaveService.validateAndSanitize(new CreateBoardFromDraftRequest(
                "Draft Board", twoColumns,
                List.of(new DraftTaskInput(0, "Write API", null, null, List.of("1", "2", "3", "4", "5", "6"))))));
    }

    @Test
    void fingerprintCoversPriorityAndChecklist() {
        CreateBoardFromDraftRequest base = validRequest();
        CreateBoardFromDraftRequest withPriority = new CreateBoardFromDraftRequest(
                base.name(), base.columns(),
                List.of(new DraftTaskInput(0, "Write docs", "Desc", TaskPriority.URGENT, List.of())));
        CreateBoardFromDraftRequest withChecklist = new CreateBoardFromDraftRequest(
                base.name(), base.columns(),
                List.of(new DraftTaskInput(0, "Write docs", "Desc", null, List.of("Step one"))));

        String fpBase = BoardDraftSaveService.computeFingerprint(BoardDraftSaveService.validateAndSanitize(base));
        String fpPriority = BoardDraftSaveService.computeFingerprint(
                BoardDraftSaveService.validateAndSanitize(withPriority));
        String fpChecklist = BoardDraftSaveService.computeFingerprint(
                BoardDraftSaveService.validateAndSanitize(withChecklist));

        assertThat(fpBase).isNotEqualTo(fpPriority).isNotEqualTo(fpChecklist);
    }

    private static CreateBoardFromDraftRequest validRequest() {
        return new CreateBoardFromDraftRequest(
                "Launch Board",
                List.of(
                        new DraftColumnInput("To Do", ColumnStatusCategory.TODO),
                        new DraftColumnInput("Done", ColumnStatusCategory.DONE)),
                List.of(new DraftTaskInput(0, "Write docs", "Desc")));
    }

    private static void assertValidationError(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException api = (BoardApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.code()).isEqualTo("VALIDATION_ERROR");
                });
    }

    private static void setField(Object target, String name, Object value) {
        Class<?> current = target.getClass();
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException(exception);
            }
        }
        throw new IllegalStateException("Field not found: " + name);
    }
}
