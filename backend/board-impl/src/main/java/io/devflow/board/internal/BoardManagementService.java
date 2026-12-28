package io.devflow.board.internal;

import io.devflow.board.api.BoardPageResponse;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardResponse;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.ColumnResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateBoardRequest;
import io.devflow.board.api.CreateColumnRequest;
import io.devflow.board.internal.dto.PatchBoardRequest;
import io.devflow.board.internal.dto.PatchColumnRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.repository.BoardAutomationExecutionRepository;
import io.devflow.board.internal.repository.BoardAutomationRuleRepository;
import io.devflow.board.internal.repository.BoardCustomFieldRepository;
import io.devflow.board.internal.repository.BoardDraftSaveReceiptRepository;
import io.devflow.board.internal.repository.BoardFilterPresetRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository;
import io.devflow.board.internal.repository.BoardRecurringTaskRunRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.BoardTaskTemplateRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import io.devflow.board.internal.repository.TaskCustomFieldValueRepository;
import io.devflow.board.internal.repository.TaskLinkRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Board and column use cases. All authorization decisions are delegated to Auth by typed event. */
@Service
public class BoardManagementService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_COLUMNS_PER_BOARD = 100;
    private static final int MAX_DESCRIPTION_CODE_POINTS = 10_000;
    private static final int MIN_WIP_LIMIT = 1;
    private static final int MAX_WIP_LIMIT = 500;

    private final BoardRepository boardRepository;
    private final BoardDraftSaveReceiptRepository draftSaveReceiptRepository;
    private final BoardCustomFieldRepository customFieldRepository;
    private final TaskCommentReactionRepository commentReactionRepository;
    private final TaskCustomFieldValueRepository customFieldValueRepository;
    private final BoardFilterPresetRepository filterPresetRepository;
    private final ColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final TaskLinkRepository taskLinkRepository;
    private final SprintRepository sprintRepository;
    private final TaskStatusTransitionRepository transitionRepository;
    private final BoardAutomationRuleRepository automationRuleRepository;
    private final BoardAutomationExecutionRepository automationExecutionRepository;
    private final BoardTaskTemplateRepository taskTemplateRepository;
    private final BoardRecurringTaskRepository recurringTaskRepository;
    private final BoardRecurringTaskRunRepository recurringTaskRunRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardRateLimiter rateLimiter;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final JdbcTemplate jdbcTemplate;
    private final EntityManager entityManager;
    private final TaskReferenceLifecycle taskReferences;
    private final AttachmentDeletionWorker attachmentDeletionWorker;
    private final BoardPresenceService boardPresenceService;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public BoardManagementService(
            BoardRepository boardRepository,
            BoardDraftSaveReceiptRepository draftSaveReceiptRepository,
            BoardCustomFieldRepository customFieldRepository,
            TaskCommentReactionRepository commentReactionRepository,
            TaskCustomFieldValueRepository customFieldValueRepository,
            BoardFilterPresetRepository filterPresetRepository,
            ColumnRepository columnRepository,
            TaskRepository taskRepository,
            TaskLinkRepository taskLinkRepository,
            SprintRepository sprintRepository,
            TaskStatusTransitionRepository transitionRepository,
            BoardAutomationRuleRepository automationRuleRepository,
            BoardAutomationExecutionRepository automationExecutionRepository,
            BoardTaskTemplateRepository taskTemplateRepository,
            BoardRecurringTaskRepository recurringTaskRepository,
            BoardRecurringTaskRunRepository recurringTaskRunRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardRateLimiter rateLimiter,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            JdbcTemplate jdbcTemplate,
            EntityManager entityManager,
            @Nullable TaskReferenceLifecycle taskReferences,
            @Nullable AttachmentDeletionWorker attachmentDeletionWorker,
            BoardPresenceService boardPresenceService,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.boardRepository = boardRepository;
        this.draftSaveReceiptRepository = draftSaveReceiptRepository;
        this.customFieldRepository = customFieldRepository;
        this.commentReactionRepository = commentReactionRepository;
        this.customFieldValueRepository = customFieldValueRepository;
        this.filterPresetRepository = filterPresetRepository;
        this.columnRepository = columnRepository;
        this.taskRepository = taskRepository;
        this.taskLinkRepository = taskLinkRepository;
        this.sprintRepository = sprintRepository;
        this.transitionRepository = transitionRepository;
        this.automationRuleRepository = automationRuleRepository;
        this.automationExecutionRepository = automationExecutionRepository;
        this.taskTemplateRepository = taskTemplateRepository;
        this.recurringTaskRepository = recurringTaskRepository;
        this.recurringTaskRunRepository = recurringTaskRunRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.jdbcTemplate = jdbcTemplate;
        this.entityManager = entityManager;
        this.taskReferences = taskReferences;
        this.attachmentDeletionWorker = attachmentDeletionWorker;
        this.boardPresenceService = boardPresenceService;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    @Transactional
    public BoardResponse createBoard(CreateBoardRequest request) {
        UUID actorId = actorProvider.requireUserId();
        if (request == null || request.workspaceId() == null) {
            throw BoardApiException.badRequest("WORKSPACE_ID_REQUIRED", "workspaceId is required.");
        }
        if (!permissionService.isMember(actorId, request.workspaceId())) {
            throw BoardApiException.forbidden();
        }
        rateLimiter.check(actorId);

        String name = cleanRequiredName(request.name(), 255, "name");
        String description = cleanDescription(request.description());
        BoardEntity board = new BoardEntity(request.workspaceId(), name);
        board.setDescription(description);
        board = boardRepository.saveAndFlush(board);
        auditService.record(actorId, "CREATE", "BOARD", board.getId(), board.getWorkspaceId(),
                List.of("workspaceId", "name", "description"));
        return toResponse(board, List.of());
    }

    @Transactional(readOnly = true)
    public BoardPageResponse listBoards(UUID workspaceId, int page, int size, boolean includeArchived) {
        UUID actorId = actorProvider.requireUserId();
        if (workspaceId == null) {
            throw BoardApiException.badRequest("WORKSPACE_ID_REQUIRED", "workspaceId is required.");
        }
        validatePage(page, size);
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.forbidden();
        }

        Sort sort = Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id"));
        PageRequest pageable = PageRequest.of(page, size, sort);
        Page<BoardEntity> boards = includeArchived
                ? boardRepository.findByWorkspaceId(workspaceId, pageable)
                : boardRepository.findByWorkspaceIdAndArchivedFalse(workspaceId, pageable);
        List<BoardSummary> items = boards.getContent().stream().map(BoardManagementService::toSummary).toList();
        return new BoardPageResponse(items, page, size, boards.getTotalElements(), boards.getTotalPages());
    }

    @Transactional(readOnly = true)
    public BoardResponse getBoard(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = requireAccessibleBoard(boardId, actorId);
        return toResponse(board, columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId)
                .stream().map(BoardManagementService::toResponse).toList());
    }

    @Transactional
    public BoardResponse updateBoard(UUID boardId, PatchBoardRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = requireLockedAccessibleBoard(boardId, actorId);
        validatePatchFields(request == null ? Set.of() : request.unknownFields());
        if (request == null || request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }
        rateLimiter.check(actorId);

        if (board.isArchived()) {
            boolean restoreOnly = request.hasArchived() && Boolean.FALSE.equals(request.archived())
                    && request.suppliedFields().size() == 1;
            if (!restoreOnly) {
                throw BoardApiException.conflict("BOARD_ARCHIVED", "Restore the board before changing it.");
            }
        }

        List<String> changedFields = new ArrayList<>();
        if (request.hasName()) {
            String name = cleanRequiredName(request.name(), 255, "name");
            if (!name.equals(board.getName())) {
                board.setName(name);
                changedFields.add("name");
            }
        }
        if (request.hasDescription()) {
            String description = cleanDescription(request.description());
            if (!java.util.Objects.equals(description, board.getDescription())) {
                board.setDescription(description);
                changedFields.add("description");
            }
        }
        if (request.hasArchived()) {
            if (request.archived() == null) {
                throw BoardApiException.badRequest("ARCHIVED_REQUIRED", "archived must be true or false.");
            }
            if (board.isArchived() != request.archived()) {
                board.setArchived(request.archived());
                changedFields.add("archived");
            }
        }

        if (!changedFields.isEmpty()) {
            String action = changedFields.contains("archived")
                    ? (board.isArchived() ? "ARCHIVE" : "RESTORE") : "UPDATE";
            auditService.record(actorId, action, "BOARD", board.getId(), board.getWorkspaceId(), changedFields);
            realtimePublisher.publish(board.getId(), BoardMutationType.BOARD_UPDATED,
                    new BoardMutationData(null, null, null, null, null, null, List.of(), changedFields,
                            List.of(BoardRefreshTarget.BOARD)), actorId);
        }
        return toResponse(board, columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId)
                .stream().map(BoardManagementService::toResponse).toList());
    }

    @Transactional
    public void deleteBoard(UUID boardId) {
        if (attachmentDeletionWorker == null || taskReferences == null) throw BoardApiException.notFound();
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = requireLockedAccessibleBoard(boardId, actorId);
        rateLimiter.check(actorId);
        UUID workspaceId = board.getWorkspaceId();
        auditService.record(actorId, "DELETE", "BOARD", boardId, workspaceId,
                List.of("board", "columns", "tasks", "comments", "attachments", "tags", "links"));
        realtimePublisher.publish(boardId, BoardMutationType.BOARD_DELETED,
                new BoardMutationData(null, null, null, null, null, null, List.of(), List.of("deleted"),
                        List.of(BoardRefreshTarget.BOARD)), actorId);
        attachmentDeletionWorker.enqueueForBoardAndDeleteMetadata(boardId);
        taskReferences.removeBoard(boardId, workspaceId);
        commentReactionRepository.deleteByBoardId(boardId);
        taskLinkRepository.deleteByBoardId(boardId);
        customFieldValueRepository.deleteByBoardId(boardId);
        customFieldRepository.deleteByBoardId(boardId);
        filterPresetRepository.deleteByBoardId(boardId);
        recurringTaskRunRepository.deleteByBoardId(boardId);
        recurringTaskRepository.deleteByBoardId(boardId);
        automationExecutionRepository.deleteByBoardId(boardId);
        automationRuleRepository.deleteByBoardId(boardId);
        taskTemplateRepository.deleteByBoardId(boardId);
        transitionRepository.deleteByBoardId(boardId);
        sprintRepository.deleteByBoardId(boardId);
        draftSaveReceiptRepository.deleteByBoardId(boardId);
        int deleted = jdbcTemplate.update("DELETE FROM boards WHERE id = ?", boardId);
        if (deleted != 1) {
            throw BoardApiException.notFound();
        }
        entityManager.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    boardPresenceService.evictBoard(boardId);
                }
            });
        }
    }

    @Transactional
    public ColumnResponse createColumn(UUID boardId, CreateColumnRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = requireLockedAccessibleBoard(boardId, actorId);
        requireActive(board);
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Column data is required.");
        }
        String name = cleanRequiredName(request.name(), 100, "name");
        if (request.statusCategory() == null) {
            throw BoardApiException.badRequest("STATUS_CATEGORY_REQUIRED", "statusCategory is required.");
        }
        Integer wipLimit = validateWipLimit(request.wipLimit());
        rateLimiter.check(actorId);

        List<ColumnEntity> columns = columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId);
        if (columns.size() >= MAX_COLUMNS_PER_BOARD) {
            throw BoardApiException.conflict("COLUMN_LIMIT_REACHED", "A board may contain at most 100 columns.");
        }
        normalizePositions(columns);
        ColumnEntity column = new ColumnEntity(board, name, columns.size(), toEntityCategory(request.statusCategory()));
        column.setWipLimit(wipLimit);
        column = columnRepository.saveAndFlush(column);
        List<String> auditFields = new ArrayList<>(List.of("boardId", "name", "position", "statusCategory"));
        List<String> eventFields = new ArrayList<>(List.of("name", "position", "statusCategory"));
        if (wipLimit != null) {
            auditFields.add("wipLimit");
            eventFields.add("wipLimit");
            recordWipMetric("success");
        }
        auditService.record(actorId, "CREATE", "COLUMN", column.getId(), board.getWorkspaceId(), auditFields);
        realtimePublisher.publish(boardId, BoardMutationType.COLUMN_CREATED,
                new BoardMutationData(null, column.getId(), null, null, null, column.getPosition(),
                        List.of(column.getId()), eventFields,
                        List.of(BoardRefreshTarget.COLUMNS)), actorId);
        return toResponse(column);
    }

    @Transactional(readOnly = true)
    public List<ColumnResponse> listColumns(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        requireAccessibleBoard(boardId, actorId);
        return columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId).stream()
                .map(BoardManagementService::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public ColumnResponse getColumn(UUID columnId) {
        UUID actorId = actorProvider.requireUserId();
        ColumnEntity column = columnRepository.findById(columnId).orElseThrow(BoardApiException::notFound);
        UUID boardId = column.getBoard().getId();
        requireAccessibleBoard(boardId, actorId);
        return toResponse(column);
    }

    @Transactional
    public ColumnResponse updateColumn(UUID columnId, PatchColumnRequest request) {
        UUID actorId = actorProvider.requireUserId();
        ColumnEntity initial = columnRepository.findById(columnId).orElseThrow(BoardApiException::notFound);
        UUID boardId = initial.getBoard().getId();
        BoardEntity board = requireLockedAccessibleBoard(boardId, actorId);
        requireActive(board);
        rateLimiter.check(actorId);
        ColumnEntity column = requireFreshColumn(columnId, boardId);
        validatePatchFields(request == null ? Set.of() : request.unknownFields());
        if (request == null || request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }
        List<String> changedFields = new ArrayList<>();
        if (request.hasName()) {
            String name = cleanRequiredName(request.name(), 100, "name");
            if (!name.equals(column.getName())) {
                changedFields.add("name");
                column.setName(name);
            }
        }
        if (request.hasStatusCategory()) {
            if (request.statusCategory() == null) {
                throw BoardApiException.badRequest("STATUS_CATEGORY_REQUIRED", "statusCategory cannot be null.");
            }
            StatusCategory category = toEntityCategory(request.statusCategory());
            if (category != column.getStatusCategory()) {
                if (taskRepository.countByColumn_Id(columnId) > 0) {
                    throw BoardApiException.conflict("COLUMN_NOT_EMPTY",
                            "A column with tasks cannot change its status category.");
                }
                changedFields.add("statusCategory");
                column.setStatusCategory(category);
            }
        }
        if (request.hasWipLimit()) {
            Integer nextWipLimit = validateWipLimit(request.wipLimit());
            if (!Objects.equals(nextWipLimit, column.getWipLimit())) {
                changedFields.add("wipLimit");
                column.setWipLimit(nextWipLimit);
            }
            recordWipMetric("success");
        }

        if (!changedFields.isEmpty()) {
            auditService.record(actorId, "UPDATE", "COLUMN", columnId, board.getWorkspaceId(), changedFields);
            realtimePublisher.publish(boardId, BoardMutationType.COLUMN_UPDATED,
                    new BoardMutationData(null, columnId, null, null, null, null, List.of(columnId), changedFields,
                            List.of(BoardRefreshTarget.COLUMNS, BoardRefreshTarget.TASK_DETAIL)), actorId);
        }
        return toResponse(column);
    }

    @Transactional
    public void deleteColumn(UUID columnId) {
        UUID actorId = actorProvider.requireUserId();
        ColumnEntity initial = columnRepository.findById(columnId).orElseThrow(BoardApiException::notFound);
        UUID boardId = initial.getBoard().getId();
        BoardEntity board = requireLockedAccessibleBoard(boardId, actorId);
        requireActive(board);
        rateLimiter.check(actorId);
        ColumnEntity column = columnRepository.findByIdAndBoard_Id(columnId, boardId)
                .orElseThrow(BoardApiException::notFound);
        if (taskRepository.countByColumn_Id(columnId) > 0) {
            throw BoardApiException.conflict("COLUMN_NOT_EMPTY", "Move or delete the tasks before deleting this column. "
                    + "Restore archived tasks first.");
        }
        int fromPosition = column.getPosition();
        List<ColumnEntity> columns = columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId);
        columns.removeIf(candidate -> candidate.getId().equals(columnId));
        recurringTaskRunRepository.deleteByColumnId(columnId);
        recurringTaskRepository.deleteByColumnId(columnId);
        columnRepository.delete(column);
        for (int index = 0; index < columns.size(); index++) {
            columns.get(index).setPosition(index);
        }
        auditService.record(actorId, "DELETE", "COLUMN", columnId, board.getWorkspaceId(), List.of("column"));
        realtimePublisher.publish(boardId, BoardMutationType.COLUMN_DELETED,
                new BoardMutationData(null, columnId, null, null, fromPosition, null, List.of(columnId),
                        List.of("deleted", "position"), List.of(BoardRefreshTarget.COLUMNS)), actorId);
    }

    @Transactional
    public List<ColumnResponse> reorderColumn(UUID columnId, int targetPosition) {
        UUID actorId = actorProvider.requireUserId();
        ColumnEntity initial = columnRepository.findById(columnId).orElseThrow(BoardApiException::notFound);
        UUID boardId = initial.getBoard().getId();
        BoardEntity board = requireLockedAccessibleBoard(boardId, actorId);
        requireActive(board);
        rateLimiter.check(actorId);
        requireFreshColumn(columnId, boardId);

        List<ColumnEntity> columns = columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId);
        int oldIndex = indexOf(columns, columnId);
        int oldPosition = columns.get(oldIndex).getPosition();
        if (targetPosition < 0 || targetPosition >= columns.size()) {
            throw BoardApiException.badRequest("INVALID_POSITION",
                    "position must be between 0 and " + (columns.size() - 1) + ".");
        }
        List<ColumnEntity> reordered = new ArrayList<>(columns);
        ColumnEntity moving = reordered.remove(oldIndex);
        reordered.add(targetPosition, moving);

        boolean changed = false;
        for (int index = 0; index < reordered.size(); index++) {
            ColumnEntity column = reordered.get(index);
            if (!column.getId().equals(columns.get(index).getId()) || column.getPosition() != index) {
                changed = true;
            }
            column.setPosition(index);
        }
        if (changed) {
            auditService.record(actorId, "REORDER", "COLUMN", columnId, board.getWorkspaceId(),
                    List.of("position"));
            int newPosition = moving.getPosition();
            realtimePublisher.publish(boardId, BoardMutationType.COLUMN_REORDERED,
                    new BoardMutationData(null, columnId, null, null, oldPosition, newPosition,
                            reordered.stream().map(ColumnEntity::getId).toList(), List.of("position"),
                            List.of(BoardRefreshTarget.COLUMNS)), actorId);
        }
        return reordered.stream().map(BoardManagementService::toResponse).toList();
    }

    private BoardEntity requireAccessibleBoard(UUID boardId, UUID actorId) {
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, board.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private BoardEntity requireLockedAccessibleBoard(UUID boardId, UUID actorId) {
        requireAccessibleBoard(boardId, actorId);
        BoardEntity locked = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        // The first read may have happened before waiting for another mutation's board lock.
        // Refresh the managed row so archive/workspace decisions use the just-committed state.
        entityManager.refresh(locked);
        if (!permissionService.isMember(actorId, locked.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return locked;
    }

    /**
     * Re-reads a column after its board lock is held. The column was first loaded to find its board,
     * possibly before waiting for another mutation's lock; without a refresh Hibernate keeps that stale
     * managed instance and the full-row UPDATE would overwrite the fields the previous holder committed.
     */
    private ColumnEntity requireFreshColumn(UUID columnId, UUID boardId) {
        ColumnEntity column = columnRepository.findByIdAndBoard_Id(columnId, boardId)
                .orElseThrow(BoardApiException::notFound);
        entityManager.refresh(column);
        return column;
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.conflict("BOARD_ARCHIVED", "Restore the board before changing its columns.");
        }
    }

    private static void validatePage(int page, int size) {
        if (page < 0) {
            throw BoardApiException.badRequest("INVALID_PAGE", "page must not be negative.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw BoardApiException.badRequest("INVALID_PAGE_SIZE", "size must be between 1 and 100.");
        }
    }

    private static void validatePatchFields(Set<String> unknownFields) {
        if (!unknownFields.isEmpty()) {
            throw BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
        }
    }

    private static String cleanRequiredName(String value, int maxCodePoints, String field) {
        if (value == null) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", field + " is required.");
        }
        String cleaned = PlainText.singleLine(value);
        if (!PlainText.hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", field + " must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > maxCodePoints) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", field + " exceeds the maximum length.");
        }
        return cleaned;
    }

    private static String cleanDescription(String value) {
        if (value == null) {
            return null;
        }
        String cleaned = PlainText.multiLine(value);
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_DESCRIPTION_CODE_POINTS) {
            throw BoardApiException.badRequest("DESCRIPTION_TOO_LONG", "description exceeds 10000 characters.");
        }
        return cleaned;
    }

    private static int indexOf(List<ColumnEntity> columns, UUID columnId) {
        for (int index = 0; index < columns.size(); index++) {
            if (columns.get(index).getId().equals(columnId)) {
                return index;
            }
        }
        throw BoardApiException.notFound();
    }

    private static void normalizePositions(List<ColumnEntity> columns) {
        for (int index = 0; index < columns.size(); index++) {
            columns.get(index).setPosition(index);
        }
    }

    private static StatusCategory toEntityCategory(ColumnStatusCategory category) {
        return StatusCategory.valueOf(category.name());
    }

    private static BoardSummary toSummary(BoardEntity board) {
        return new BoardSummary(board.getId(), board.getWorkspaceId(), board.getName(), board.getDescription(),
                board.isArchived(), board.getCreatedAt(), board.getUpdatedAt());
    }

    private BoardResponse toResponse(BoardEntity board, List<ColumnResponse> columns) {
        return new BoardResponse(board.getId(), board.getWorkspaceId(), board.getName(), board.getDescription(),
                board.isArchived(), board.getCreatedAt(), board.getUpdatedAt(), columns);
    }

    private Integer validateWipLimit(Integer wipLimit) {
        if (wipLimit == null) {
            return null;
        }
        if (wipLimit < MIN_WIP_LIMIT || wipLimit > MAX_WIP_LIMIT) {
            recordWipMetric("invalid");
            throw BoardApiException.badRequest(
                    "INVALID_WIP_LIMIT",
                    "wipLimit must be an integer between " + MIN_WIP_LIMIT + " and " + MAX_WIP_LIMIT + ", or null.");
        }
        return wipLimit;
    }

    private void recordWipMetric(String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.wip.updates", "outcome", outcome).increment();
            }
        } catch (RuntimeException ignored) {
            // Observability failure must never break column mutations.
        }
    }

    private static ColumnResponse toResponse(ColumnEntity column) {
        return new ColumnResponse(column.getId(), column.getBoard().getId(), column.getName(), column.getPosition(),
                ColumnStatusCategory.valueOf(column.getStatusCategory().name()),
                column.getCreatedAt(), column.getUpdatedAt(), column.getWipLimit());
    }
}
