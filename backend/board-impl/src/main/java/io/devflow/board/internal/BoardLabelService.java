package io.devflow.board.internal;

import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.CreateLabelRequest;
import io.devflow.board.api.LabelResponse;
import io.devflow.board.internal.dto.PatchLabelRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskLabelEntity;
import io.devflow.board.internal.entity.TaskLabelMappingEntity;
import io.devflow.board.internal.entity.TaskLabelMappingId;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskLabelMappingRepository;
import io.devflow.board.internal.repository.TaskLabelRepository;
import io.devflow.board.internal.repository.TaskRepository;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * Board-scoped label catalog and idempotent task assignment use cases (T-053).
 *
 * <p>Every mutation takes the existing Board write lock, so concurrent catalog creates and
 * attaches cannot bypass the per-board or per-task caps, and a concurrent delete cannot leave an
 * orphan assignment. Reads use a batched projection owned by {@link TaskLabelReader}.
 */
@Service
public class BoardLabelService {

    private static final int MAX_LABELS_PER_BOARD = 50;
    private static final int MAX_LABELS_PER_TASK = 10;
    private static final int MAX_NAME_CODE_POINTS = 50;
    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-F]{6}$");

    private final TaskLabelRepository labelRepository;
    private final TaskLabelMappingRepository mappingRepository;
    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardLabelRateLimiter rateLimiter;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardLabelMetrics metrics;
    private final EntityManager entityManager;

    public BoardLabelService(
            TaskLabelRepository labelRepository,
            TaskLabelMappingRepository mappingRepository,
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            TaskRepository taskRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardLabelRateLimiter rateLimiter,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            BoardLabelMetrics metrics,
            EntityManager entityManager) {
        this.labelRepository = labelRepository;
        this.mappingRepository = mappingRepository;
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.taskRepository = taskRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.rateLimiter = rateLimiter;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true)
    public List<LabelResponse> listLabels(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkRead(actorId);
            requireAccessibleBoard(boardId, actorId);
            List<LabelResponse> labels = labelRepository.findByBoardIdOrderByNameAscIdAsc(boardId).stream()
                    .map(BoardLabelService::toResponse)
                    .toList();
            metrics.record("catalog_list", "success");
            return labels;
        } catch (BoardApiException exception) {
            metrics.record("catalog_list", "rejected");
            throw exception;
        }
    }

    @Transactional
    public LabelResponse createLabel(UUID boardId, CreateLabelRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkWrite(actorId);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            if (request == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Label data is required.");
            }
            String name = cleanName(request.name());
            String color = normalizeColor(request.color());
            if (labelRepository.findByBoardIdAndNameIgnoreCase(boardId, name).isPresent()) {
                throw BoardApiException.conflict("LABEL_NAME_TAKEN", "A label with this name already exists on the board.");
            }
            if (labelRepository.countByBoardId(boardId) >= MAX_LABELS_PER_BOARD) {
                throw BoardApiException.conflict("LABEL_LIMIT_REACHED", "A board may have at most 50 labels.");
            }

            TaskLabelEntity label = labelRepository.saveAndFlush(new TaskLabelEntity(boardId, name, color));
            auditService.record(actorId, "CREATE", "BOARD", boardId, board.getWorkspaceId(),
                    List.of("labels", "name", "color"));
            realtimePublisher.publish(boardId, BoardMutationType.LABEL_CATALOG_CHANGED,
                    new BoardMutationData(null, null, null, null, null, null, List.of(),
                            List.of("labels", "name", "color"), List.of(BoardRefreshTarget.LABEL_CATALOG)), actorId);
            metrics.record("catalog_create", "success");
            return toResponse(label);
        } catch (BoardApiException exception) {
            metrics.record("catalog_create", "rejected");
            throw exception;
        }
    }

    @Transactional
    public LabelResponse updateLabel(UUID boardId, UUID labelId, PatchLabelRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkWrite(actorId);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            validatePatchFields(request == null ? Set.of() : request.unknownFields());
            if (request == null || request.suppliedFields().isEmpty()) {
                throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
            }
            TaskLabelEntity label = labelRepository.findByIdAndBoardId(labelId, boardId)
                    .orElseThrow(BoardApiException::notFound);

            List<String> changedFields = new ArrayList<>();
            if (request.hasName()) {
                String name = cleanName(request.name());
                if (!name.equals(label.getName())) {
                    labelRepository.findByBoardIdAndNameIgnoreCase(boardId, name)
                            .filter(existing -> !existing.getId().equals(labelId))
                            .ifPresent(existing -> {
                                throw BoardApiException.conflict("LABEL_NAME_TAKEN",
                                        "A label with this name already exists on the board.");
                            });
                    label.setName(name);
                    changedFields.add("name");
                }
            }
            if (request.hasColor()) {
                String color = normalizeColor(request.color());
                if (!color.equals(label.getColor())) {
                    label.setColor(color);
                    changedFields.add("color");
                }
            }

            if (!changedFields.isEmpty()) {
                labelRepository.flush();
                auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), changedFields);
                publishCatalogRefresh(boardId, actorId, changedFields);
            }
            metrics.record("catalog_update", changedFields.isEmpty() ? "noop" : "success");
            return toResponse(label);
        } catch (BoardApiException exception) {
            metrics.record("catalog_update", "rejected");
            throw exception;
        }
    }

    @Transactional
    public void deleteLabel(UUID boardId, UUID labelId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkWrite(actorId);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            TaskLabelEntity label = labelRepository.findByIdAndBoardId(labelId, boardId)
                    .orElseThrow(BoardApiException::notFound);
            auditService.record(actorId, "DELETE", "BOARD", boardId, board.getWorkspaceId(),
                    List.of("labels", "deleted"));
            publishCatalogRefresh(boardId, actorId, List.of("labels", "deleted"));
            labelRepository.delete(label);
            labelRepository.flush();
            entityManager.clear();
            metrics.record("catalog_delete", "success");
        } catch (BoardApiException exception) {
            metrics.record("catalog_delete", "rejected");
            throw exception;
        }
    }

    // T-054 integration: when archived tasks ship, reject attach/detach for an archived task here.
    @Transactional
    public void attachLabel(UUID taskId, UUID labelId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkWrite(actorId);
            UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
            if (!task.getColumn().getBoard().getId().equals(boardId)) {
                throw BoardApiException.notFound();
            }
            labelRepository.findByIdAndBoardId(labelId, boardId).orElseThrow(BoardApiException::notFound);
            if (mappingRepository.findByTaskIdAndLabelId(taskId, labelId).isPresent()) {
                metrics.record("task_attach", "noop");
                return;
            }
            if (mappingRepository.countByTaskId(taskId) >= MAX_LABELS_PER_TASK) {
                throw BoardApiException.conflict("TASK_LABEL_LIMIT_REACHED", "A task may have at most 10 labels.");
            }

            mappingRepository.saveAndFlush(new TaskLabelMappingEntity(new TaskLabelMappingId(taskId, labelId)));
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("labels"));
            publishAssignmentRefresh(boardId, task, actorId);
            metrics.record("task_attach", "success");
        } catch (BoardApiException exception) {
            metrics.record("task_attach", "rejected");
            throw exception;
        }
    }

    // T-054 integration: same archived-task guard as attach.
    @Transactional
    public void detachLabel(UUID taskId, UUID labelId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            rateLimiter.checkWrite(actorId);
            UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
            if (!task.getColumn().getBoard().getId().equals(boardId)) {
                throw BoardApiException.notFound();
            }
            labelRepository.findByIdAndBoardId(labelId, boardId).orElseThrow(BoardApiException::notFound);
            var mapping = mappingRepository.findByTaskIdAndLabelId(taskId, labelId).orElse(null);
            if (mapping == null) {
                metrics.record("task_detach", "noop");
                return;
            }

            mappingRepository.delete(mapping);
            mappingRepository.flush();
            auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("labels"));
            publishAssignmentRefresh(boardId, task, actorId);
            metrics.record("task_detach", "success");
        } catch (BoardApiException exception) {
            metrics.record("task_detach", "rejected");
            throw exception;
        }
    }

    private void publishCatalogRefresh(UUID boardId, UUID actorId, List<String> changedFields) {
        List<UUID> columnIds = columnRepository.findAllByBoard_IdOrderByPositionAscIdAsc(boardId).stream()
                .map(ColumnEntity::getId)
                .toList();
        realtimePublisher.publish(boardId, BoardMutationType.LABEL_CATALOG_CHANGED,
                new BoardMutationData(null, null, null, null, null, null, columnIds, changedFields,
                        List.of(BoardRefreshTarget.LABEL_CATALOG, BoardRefreshTarget.TASK_LISTS,
                                BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    private void publishAssignmentRefresh(UUID boardId, TaskEntity task, UUID actorId) {
        UUID columnId = task.getColumn().getId();
        realtimePublisher.publish(boardId, BoardMutationType.CARD_LABELS_CHANGED,
                new BoardMutationData(task.getId(), columnId, null, null, null, null, List.of(columnId),
                        List.of("labels"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    private BoardEntity requireAccessibleBoard(UUID boardId, UUID actorId) {
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, board.getWorkspaceId());
        return board;
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        requireAccessibleBoard(boardId, actorId);
        BoardEntity locked = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(locked);
        requireMember(actorId, locked.getWorkspaceId());
        return locked;
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static void validatePatchFields(Set<String> unknownFields) {
        if (!unknownFields.isEmpty()) {
            throw BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
        }
    }

    private static String cleanName(String value) {
        if (value == null) {
            throw BoardApiException.badRequest("LABEL_NAME_REQUIRED", "name is required.");
        }
        String cleaned = Jsoup.clean(value, Safelist.none()).strip();
        if (!StringUtils.hasText(cleaned)) {
            throw BoardApiException.badRequest("LABEL_NAME_REQUIRED", "name must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_CODE_POINTS) {
            throw BoardApiException.badRequest("LABEL_NAME_TOO_LONG", "name exceeds 50 characters.");
        }
        return cleaned;
    }

    private static String normalizeColor(String value) {
        if (value == null) {
            throw BoardApiException.badRequest("LABEL_COLOR_REQUIRED", "color is required.");
        }
        String normalized = value.strip().toUpperCase(Locale.ROOT);
        if (!HEX_COLOR.matcher(normalized).matches()) {
            throw BoardApiException.badRequest("LABEL_COLOR_INVALID",
                    "color must be a six-digit hex value like #4F46E5.");
        }
        return normalized;
    }

    private static LabelResponse toResponse(TaskLabelEntity label) {
        return new LabelResponse(label.getId(), label.getBoardId(), label.getName(), label.getColor());
    }
}