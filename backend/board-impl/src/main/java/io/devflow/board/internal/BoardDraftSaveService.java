package io.devflow.board.internal;

import io.devflow.board.api.BoardResponse;
import io.devflow.board.api.ColumnResponse;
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
import io.devflow.board.internal.entity.TaskChecklistItemEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskStatusTransitionEntity;
import io.devflow.board.internal.repository.BoardDraftSaveReceiptRepository;
import io.devflow.board.internal.repository.BoardPlanReceiptRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Atomic Board-owned persistence for user-reviewed AI board drafts
 * ({@code POST /api/v1/workspaces/{workspaceId}/boards/from-draft}, T-073).
 *
 * <p>Preserves all Board invariants inside one transaction: workspace membership &amp; {@link UserWriteLock},
 * {@link BoardRateLimiter}, input sanitization, unique case-insensitive column names, {@link ColumnStatusCategory},
 * ordered columns and per-column task positions, LexoRank {@code backlogRank}, initial
 * {@link TaskStatusTransitionEntity} rows, audit entries, after-commit task creation events, and 24-hour
 * {@code Idempotency-Key} replay/conflict protection.
 */
@Service
public class BoardDraftSaveService {

    private static final Logger log = LoggerFactory.getLogger(BoardDraftSaveService.class);

    static final Duration RECEIPT_TTL = Duration.ofHours(24);
    static final int MAX_BOARD_NAME_CODE_POINTS = CreateBoardFromDraftRequest.MAX_BOARD_NAME_LENGTH;
    static final int MAX_COLUMN_NAME_CODE_POINTS = 100;
    static final int MAX_TASK_TITLE_CODE_POINTS = 200;
    static final int MAX_TASK_DESCRIPTION_CODE_POINTS = 1_000;
    static final int MAX_TASK_CHECKLIST_ITEMS = DraftTaskInput.MAX_CHECKLIST_ITEMS;
    static final int MAX_TASK_CHECKLIST_ITEM_CODE_POINTS = DraftTaskInput.MAX_CHECKLIST_ITEM_LENGTH;
    static final int PURGE_BATCH_SIZE = 500;
    static final int MAX_PURGE_BATCHES_PER_RUN = 10;

    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final TaskStatusTransitionRepository transitionRepository;
    private final TaskChecklistItemRepository checklistItemRepository;
    private final BoardDraftSaveReceiptRepository receiptRepository;
    private final BoardPlanReceiptRepository planReceiptRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardRateLimiter rateLimiter;
    private final BoardAuditService auditService;
    private final TaskEventPublisher taskEventPublisher;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate replayReadTx;
    private final TransactionTemplate purgeTx;
    private final Clock clock;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardDraftSaveService(
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            TaskRepository taskRepository,
            TaskStatusTransitionRepository transitionRepository,
            TaskChecklistItemRepository checklistItemRepository,
            BoardDraftSaveReceiptRepository receiptRepository,
            BoardPlanReceiptRepository planReceiptRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardRateLimiter rateLimiter,
            BoardAuditService auditService,
            TaskEventPublisher taskEventPublisher,
            PlatformTransactionManager transactionManager,
            ObjectProvider<Clock> clockProvider,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.taskRepository = taskRepository;
        this.transitionRepository = transitionRepository;
        this.checklistItemRepository = checklistItemRepository;
        this.receiptRepository = receiptRepository;
        this.planReceiptRepository = planReceiptRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.auditService = auditService;
        this.taskEventPublisher = taskEventPublisher;
        this.clock = clockProvider == null ? Clock.systemUTC() : clockProvider.getIfAvailable(Clock::systemUTC);
        this.meterRegistryProvider = meterRegistryProvider;

        TransactionTemplate write = new TransactionTemplate(transactionManager);
        write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.writeTx = write;

        TransactionTemplate replayRead = new TransactionTemplate(transactionManager);
        replayRead.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        replayRead.setReadOnly(true);
        this.replayReadTx = replayRead;

        TransactionTemplate purge = new TransactionTemplate(transactionManager);
        purge.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.purgeTx = purge;
    }

    /** Result of saving a reviewed board draft: newly created ({@code replayed == false}) or idempotent replay. */
    public record Result(BoardResponse board, boolean replayed) {}

    public Result createBoardFromDraft(
            UUID workspaceId, String idempotencyKeyHeader, CreateBoardFromDraftRequest request) {
        String outcome = "error";
        try {
            UUID actorId = actorProvider.requireUserId();
            if (workspaceId == null) {
                throw BoardApiException.badRequest("VALIDATION_ERROR", "workspaceId is required.");
            }
            UUID idempotencyKey = parseOptionalIdempotencyKey(idempotencyKeyHeader);
            String[] computedFingerprint = new String[1];

            try {
                Result result = writeTx.execute(status -> createInSingleTransaction(
                        workspaceId, actorId, idempotencyKey, request, computedFingerprint));
                if (result == null) {
                    throw new IllegalStateException("Draft board creation transaction returned null");
                }
                outcome = result.replayed() ? "replayed" : "created";
                return result;
            } catch (DataIntegrityViolationException conflict) {
                if (idempotencyKey != null && computedFingerprint[0] != null) {
                    Optional<Result> resolved = resolveConcurrentIdempotentRetry(
                            workspaceId, actorId, idempotencyKey, computedFingerprint[0]);
                    if (resolved.isPresent()) {
                        outcome = "replayed";
                        return resolved.get();
                    }
                }
                throw conflict;
            }
        } catch (BoardApiException exception) {
            outcome = metricOutcomeFor(exception);
            throw exception;
        } finally {
            recordMetric(outcome);
        }
    }

    private Result createInSingleTransaction(
            UUID workspaceId,
            UUID actorId,
            UUID idempotencyKey,
            CreateBoardFromDraftRequest request,
            String[] computedFingerprint) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.forbidden();
        }
        rateLimiter.check(actorId);

        NormalizedDraft draft = validateAndSanitize(request);
        String fingerprint = computeFingerprint(draft);
        computedFingerprint[0] = fingerprint;
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);

        BoardDraftSaveReceiptId receiptId = null;
        if (idempotencyKey != null) {
            receiptId = new BoardDraftSaveReceiptId(workspaceId, actorId, idempotencyKey);
            Optional<BoardDraftSaveReceiptEntity> existingOpt = receiptRepository.findById(receiptId);
            if (existingOpt.isPresent()) {
                BoardDraftSaveReceiptEntity existing = existingOpt.get();
                if (existing.getExpiresAt().isAfter(now)) {
                    if (!fingerprint.equals(existing.getRequestFingerprint())) {
                        throw idempotencyConflict();
                    }
                    Optional<BoardResponse> existingBoard = loadBoardResponse(existing.getBoardId());
                    if (existingBoard.isPresent()) {
                        return new Result(existingBoard.get(), true);
                    }
                    // Referenced board no longer exists (e.g., non-cascading test DB); clear stale receipt.
                    receiptRepository.deleteByBoardId(existing.getBoardId());
                    receiptRepository.flush();
                } else {
                    receiptRepository.deleteExpiredById(workspaceId, actorId, idempotencyKey, now);
                }
            }
        }

        BoardEntity board = boardRepository.saveAndFlush(new BoardEntity(workspaceId, draft.name()));

        List<ColumnEntity> createdColumns = new ArrayList<>(draft.columns().size());
        for (int index = 0; index < draft.columns().size(); index++) {
            NormalizedColumn colInput = draft.columns().get(index);
            ColumnEntity column = new ColumnEntity(
                    board, colInput.name(), index, StatusCategory.valueOf(colInput.statusCategory().name()));
            createdColumns.add(columnRepository.saveAndFlush(column));
        }

        List<String> backlogRanks = LexoRankUtil.generateInitialRanks(draft.tasks().size());
        int[] nextPositionByColumn = new int[createdColumns.size()];
        List<TaskEntity> createdTasks = new ArrayList<>(draft.tasks().size());
        for (int index = 0; index < draft.tasks().size(); index++) {
            NormalizedTask taskInput = draft.tasks().get(index);
            ColumnEntity column = createdColumns.get(taskInput.columnIndex());
            int position = nextPositionByColumn[taskInput.columnIndex()]++;
            TaskEntity task = new TaskEntity(column, taskInput.title(), position);
            task.setDescription(taskInput.description());
            if (taskInput.priority() != null) {
                task.setPriority(io.devflow.board.internal.entity.TaskPriority.valueOf(taskInput.priority().name()));
            }
            task.setBacklogRank(backlogRanks.get(index));
            task = taskRepository.saveAndFlush(task);
            createdTasks.add(task);
            for (int itemIndex = 0; itemIndex < taskInput.checklist().size(); itemIndex++) {
                checklistItemRepository.saveAndFlush(new TaskChecklistItemEntity(
                        task.getId(), taskInput.checklist().get(itemIndex), itemIndex, actorId));
            }

            Instant initialOccurredAt = task.getCreatedAt() != null ? task.getCreatedAt() : now;
            transitionRepository.saveAndFlush(new TaskStatusTransitionEntity(
                    board.getId(), task.getId(), null, column.getStatusCategory(), initialOccurredAt));
        }

        auditService.record(actorId, "CREATE", "BOARD", board.getId(), workspaceId,
                List.of("workspaceId", "name", "columns", "tasks"));
        for (ColumnEntity column : createdColumns) {
            auditService.record(actorId, "CREATE", "COLUMN", column.getId(), workspaceId,
                    List.of("boardId", "name", "position", "statusCategory"));
        }
        for (int taskIndex = 0; taskIndex < createdTasks.size(); taskIndex++) {
            TaskEntity task = createdTasks.get(taskIndex);
            List<String> taskAuditFields = new ArrayList<>(List.of("title", "priority", "position", "columnId"));
            if (task.getDescription() != null) {
                taskAuditFields.add("description");
            }
            if (!draft.tasks().get(taskIndex).checklist().isEmpty()) {
                taskAuditFields.add("checklist");
            }
            auditService.record(actorId, "CREATE", "TASK", task.getId(), workspaceId, taskAuditFields);
            taskEventPublisher.publishCreated(
                    task.getId(), board.getId(), workspaceId, task.getColumn().getId(), task.getDescription(), actorId);
        }

        if (receiptId != null) {
            BoardDraftSaveReceiptEntity receipt = new BoardDraftSaveReceiptEntity(
                    receiptId, fingerprint, board.getId(), now, now.plus(RECEIPT_TTL));
            receiptRepository.saveAndFlush(receipt);
        }

        log.info("Board created from draft correlationId={} workspaceId={} boardId={} columns={} tasks={}",
                BoardRequestContext.correlationId(), workspaceId, board.getId(),
                createdColumns.size(), createdTasks.size());
        return new Result(toResponse(board, createdColumns), false);
    }

    private Optional<Result> resolveConcurrentIdempotentRetry(
            UUID workspaceId, UUID actorId, UUID idempotencyKey, String fingerprint) {
        return replayReadTx.execute(status -> {
            BoardDraftSaveReceiptId id = new BoardDraftSaveReceiptId(workspaceId, actorId, idempotencyKey);
            Optional<BoardDraftSaveReceiptEntity> receiptOpt = receiptRepository.findById(id);
            if (receiptOpt.isEmpty()) {
                return Optional.empty();
            }
            BoardDraftSaveReceiptEntity receipt = receiptOpt.get();
            if (!receipt.getExpiresAt().isAfter(clock.instant())) {
                return Optional.empty();
            }
            if (!fingerprint.equals(receipt.getRequestFingerprint())) {
                throw idempotencyConflict();
            }
            return loadBoardResponse(receipt.getBoardId()).map(board -> new Result(board, true));
        });
    }

    /** Bounded scheduled sweep purging expired receipts of saved drafts and reviewed plans. */
    @Scheduled(
            initialDelayString = "${devflow.board.draft-save.purge-initial-delay:PT5M}",
            fixedDelayString = "${devflow.board.draft-save.purge-interval:PT1H}")
    public void scheduledPurgeExpiredReceipts() {
        try {
            int deleted = purgeExpiredReceipts();
            if (deleted > 0) {
                log.info("Purged expired board receipts count={}", deleted);
            }
        } catch (RuntimeException exception) {
            log.warn("Expired board receipt purge failed exceptionType={}",
                    exception.getClass().getSimpleName());
        }
    }

    /** Deletes expired draft receipts in bounded batches, then plan receipts older than a day; returns the total. */
    public int purgeExpiredReceipts() {
        Instant now = clock.instant();
        int totalDeleted = 0;
        for (int batch = 0; batch < MAX_PURGE_BATCHES_PER_RUN; batch++) {
            Integer deletedInBatch = purgeTx.execute(status -> {
                List<BoardDraftSaveReceiptId> expiredIds =
                        receiptRepository.findExpiredIdsBefore(now, PageRequest.of(0, PURGE_BATCH_SIZE));
                if (expiredIds.isEmpty()) {
                    return 0;
                }
                return receiptRepository.deleteExpiredByIds(expiredIds, now);
            });
            int count = deletedInBatch == null ? 0 : deletedInBatch;
            totalDeleted += count;
            if (count < PURGE_BATCH_SIZE) {
                break;
            }
        }
        // The index on created_at finds the few plans of the last hour, so one statement is enough.
        Integer plans = purgeTx.execute(status -> planReceiptRepository.deleteCreatedBefore(now.minus(RECEIPT_TTL)));
        return totalDeleted + (plans == null ? 0 : plans);
    }

    private Optional<BoardResponse> loadBoardResponse(UUID boardId) {
        return boardRepository.findById(boardId).map(board -> toResponse(
                board, columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId)));
    }

    static UUID parseOptionalIdempotencyKey(String rawHeader) {
        if (rawHeader == null) {
            return null;
        }
        String trimmed = rawHeader.strip();
        if (!CANONICAL_UUID.matcher(trimmed).matches()) {
            throw BoardApiException.badRequest("VALIDATION_ERROR", "Idempotency-Key header must be a valid UUID.");
        }
        return UUID.fromString(trimmed);
    }

    static NormalizedDraft validateAndSanitize(CreateBoardFromDraftRequest request) {
        if (request == null) {
            throw BoardApiException.badRequest("VALIDATION_ERROR", "Draft board payload is required.");
        }
        String boardName = cleanRequiredText(request.name(), MAX_BOARD_NAME_CODE_POINTS, "name");

        List<DraftColumnInput> rawColumns = request.columns();
        if (rawColumns == null
                || rawColumns.size() < CreateBoardFromDraftRequest.MIN_COLUMNS
                || rawColumns.size() > CreateBoardFromDraftRequest.MAX_COLUMNS) {
            throw BoardApiException.badRequest(
                    "VALIDATION_ERROR",
                    "columns must contain between "
                            + CreateBoardFromDraftRequest.MIN_COLUMNS + " and "
                            + CreateBoardFromDraftRequest.MAX_COLUMNS + " items.");
        }

        List<NormalizedColumn> normalizedColumns = new ArrayList<>(rawColumns.size());
        Set<String> seenColumnNames = new HashSet<>();
        for (DraftColumnInput column : rawColumns) {
            if (column == null) {
                throw BoardApiException.badRequest("VALIDATION_ERROR", "Column item must not be null.");
            }
            String columnName = cleanRequiredText(column.name(), MAX_COLUMN_NAME_CODE_POINTS, "column name");
            if (column.statusCategory() == null) {
                throw BoardApiException.badRequest("VALIDATION_ERROR", "Column statusCategory is required.");
            }
            if (!seenColumnNames.add(columnName.toLowerCase(Locale.ROOT))) {
                throw BoardApiException.badRequest(
                        "VALIDATION_ERROR", "Column names must be unique (case-insensitive).");
            }
            normalizedColumns.add(new NormalizedColumn(columnName, column.statusCategory()));
        }

        List<DraftTaskInput> rawTasks = request.tasks();
        if (rawTasks == null
                || rawTasks.size() < CreateBoardFromDraftRequest.MIN_TASKS
                || rawTasks.size() > CreateBoardFromDraftRequest.MAX_TASKS) {
            throw BoardApiException.badRequest(
                    "VALIDATION_ERROR",
                    "tasks must contain between "
                            + CreateBoardFromDraftRequest.MIN_TASKS + " and "
                            + CreateBoardFromDraftRequest.MAX_TASKS + " items.");
        }

        List<NormalizedTask> normalizedTasks = new ArrayList<>(rawTasks.size());
        for (DraftTaskInput task : rawTasks) {
            if (task == null) {
                throw BoardApiException.badRequest("VALIDATION_ERROR", "Task item must not be null.");
            }
            if (task.columnIndex() < 0 || task.columnIndex() >= normalizedColumns.size()) {
                throw BoardApiException.badRequest(
                        "VALIDATION_ERROR",
                        "Task columnIndex must be between 0 and " + (normalizedColumns.size() - 1) + ".");
            }
            String title = cleanRequiredText(task.title(), MAX_TASK_TITLE_CODE_POINTS, "task title");
            String description = cleanOptionalDescription(task.description());
            List<String> checklist = cleanChecklist(task.checklist());
            normalizedTasks.add(new NormalizedTask(
                    task.columnIndex(), title, description, task.priority(), checklist));
        }

        return new NormalizedDraft(boardName, List.copyOf(normalizedColumns), List.copyOf(normalizedTasks));
    }

    static String computeFingerprint(NormalizedDraft draft) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateString(digest, "v1");
            updateString(digest, draft.name());
            updateInt(digest, draft.columns().size());
            for (NormalizedColumn column : draft.columns()) {
                updateString(digest, column.name());
                updateString(digest, column.statusCategory().name());
            }
            updateInt(digest, draft.tasks().size());
            for (NormalizedTask task : draft.tasks()) {
                updateInt(digest, task.columnIndex());
                updateString(digest, task.title());
                updateNullableString(digest, task.description());
                updateNullableString(digest, task.priority() == null ? null : task.priority().name());
                updateInt(digest, task.checklist().size());
                for (String item : task.checklist()) {
                    updateString(digest, item);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 MessageDigest is unavailable", exception);
        }
    }

    private static void updateInt(MessageDigest digest, int value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
    }

    private static void updateString(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        updateInt(digest, bytes.length);
        digest.update(bytes);
    }

    private static void updateNullableString(MessageDigest digest, String value) {
        if (value == null) {
            updateInt(digest, -1);
            return;
        }
        updateString(digest, value);
    }

    private static String cleanRequiredText(String raw, int maxCodePoints, String fieldLabel) {
        if (raw == null) {
            throw BoardApiException.badRequest("VALIDATION_ERROR", fieldLabel + " is required.");
        }
        String cleaned = PlainText.singleLine(raw);
        if (!PlainText.hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("VALIDATION_ERROR", fieldLabel + " must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > maxCodePoints) {
            throw BoardApiException.badRequest(
                    "VALIDATION_ERROR", fieldLabel + " must not exceed " + maxCodePoints + " characters.");
        }
        return cleaned;
    }

    private static String cleanOptionalDescription(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = PlainText.multiLine(raw);
        if (!PlainText.hasVisibleText(cleaned)) {
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_TASK_DESCRIPTION_CODE_POINTS) {
            throw BoardApiException.badRequest(
                    "VALIDATION_ERROR",
                    "task description must not exceed " + MAX_TASK_DESCRIPTION_CODE_POINTS + " characters.");
        }
        return cleaned;
    }

    private static List<String> cleanChecklist(List<String> rawChecklist) {
        if (rawChecklist == null || rawChecklist.isEmpty()) {
            return List.of();
        }
        if (rawChecklist.size() > MAX_TASK_CHECKLIST_ITEMS) {
            throw BoardApiException.badRequest(
                    "VALIDATION_ERROR",
                    "task checklist must not contain more than " + MAX_TASK_CHECKLIST_ITEMS + " items.");
        }
        List<String> cleaned = new ArrayList<>(rawChecklist.size());
        for (String rawItem : rawChecklist) {
            cleaned.add(cleanRequiredText(rawItem, MAX_TASK_CHECKLIST_ITEM_CODE_POINTS, "task checklist item"));
        }
        return List.copyOf(cleaned);
    }

    private static BoardApiException idempotencyConflict() {
        return BoardApiException.conflict(
                "IDEMPOTENCY_KEY_CONFLICT",
                "This Idempotency-Key was already used with a different board draft payload.");
    }

    private static BoardResponse toResponse(BoardEntity board, List<ColumnEntity> columns) {
        List<ColumnResponse> columnResponses = columns.stream()
                .map(column -> new ColumnResponse(
                        column.getId(),
                        column.getBoard().getId(),
                        column.getName(),
                        column.getPosition(),
                        ColumnStatusCategory.valueOf(column.getStatusCategory().name()),
                        column.getCreatedAt(),
                        column.getUpdatedAt(),
                        column.getWipLimit()))
                .toList();
        return new BoardResponse(
                board.getId(),
                board.getWorkspaceId(),
                board.getName(),
                board.getDescription(),
                board.isArchived(),
                board.getCreatedAt(),
                board.getUpdatedAt(),
                columnResponses);
    }

    private static String metricOutcomeFor(BoardApiException exception) {
        return switch (exception.code()) {
            case "IDEMPOTENCY_KEY_CONFLICT" -> "conflict";
            case "VALIDATION_ERROR" -> "validation_error";
            case "WORKSPACE_ACCESS_DENIED" -> "forbidden";
            case "RATE_LIMIT_EXCEEDED" -> "rate_limited";
            case "AUTHENTICATION_REQUIRED" -> "unauthenticated";
            default -> "error";
        };
    }

    private void recordMetric(String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.draft.saves", "outcome", outcome).increment();
            }
        } catch (RuntimeException ignored) {
            // Observability failures must never break draft board creation.
        }
    }

    record NormalizedDraft(String name, List<NormalizedColumn> columns, List<NormalizedTask> tasks) {}

    record NormalizedColumn(String name, ColumnStatusCategory statusCategory) {}

    record NormalizedTask(int columnIndex, String title, String description, TaskPriority priority,
            List<String> checklist) {}
}
