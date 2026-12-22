package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateTaskFromTemplateRequest;
import io.devflow.board.api.CreateTaskTemplateRequest;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.TaskResponse;
import io.devflow.board.api.TaskTemplateResponse;
import io.devflow.board.internal.dto.PatchTaskTemplateRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardTaskTemplateEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.TaskChecklistItemEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.entity.TaskStatusTransitionEntity;
import io.devflow.board.internal.repository.BoardRecurringTaskRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.BoardTaskTemplateRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskChecklistItemRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskStatusTransitionRepository;
import io.devflow.common.event.DeletedUser;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Built-in (Bug / Feature) and custom board task templates plus atomic task instantiation (T-075).
 */
@Service
public class BoardTaskTemplateService {

    private static final Logger log = LoggerFactory.getLogger(BoardTaskTemplateService.class);
    static final int MAX_CUSTOM_TEMPLATES_PER_BOARD = 30;
    static final int MAX_CHECKLIST_ITEMS = 20;
    private static final int MAX_NAME_CODE_POINTS = 120;
    private static final int MAX_TITLE_CODE_POINTS = 255;
    private static final int MAX_DESCRIPTION_CODE_POINTS = 10_000;
    private static final int MAX_CHECKLIST_ITEM_CODE_POINTS = 200;
    private static final Set<Integer> ALLOWED_STORY_POINTS = Set.of(1, 2, 3, 5, 8, 13, 21);
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    static final String BUILT_IN_BUG_KEY = "BUG";
    static final String BUILT_IN_FEATURE_KEY = "FEATURE";
    private static final String BUILT_IN_BUG_NAME = "Bug Report";
    private static final String BUILT_IN_FEATURE_NAME = "Feature Request";

    private static final String BUILT_IN_BUG_DESCRIPTION = """
            ## Mô tả lỗi
            Mô tả ngắn gọn lỗi đang xảy ra.

            ## Các bước tái hiện
            1. Mở màn hình hoặc gọi API liên quan
            2. Thực hiện thao tác gây lỗi
            3. Quan sát kết quả thực tế

            ## Kết quả mong đợi
            Mô tả hành vi đúng theo đặc tả.

            ## Môi trường
            - Trình duyệt / Thiết bị:
            - Nhánh Git / Phiên bản:""";

    private static final List<String> BUILT_IN_BUG_CHECKLIST = List.of(
            "Tái hiện được lỗi trên môi trường phát triển",
            "Xác định nguyên nhân gốc rễ (root cause)",
            "Viết regression test kiểm chứng lỗi",
            "Xác nhận bản sửa lỗi hoạt động ổn định sau review");

    private static final String BUILT_IN_FEATURE_DESCRIPTION = """
            ## Mục tiêu tính năng
            Mô tả giá trị mang lại cho người dùng và đội ngũ phát triển.

            ## Phạm vi triển khai
            - Backend / API:
            - Frontend / UI:

            ## Tiêu chí nghiệm thu
            - Đáp ứng luồng chính và xử lý lỗi đầy đủ
            - Có kiểm thử tự động và kiểm tra bảo mật""";

    private static final List<String> BUILT_IN_FEATURE_CHECKLIST = List.of(
            "Chốt thiết kế kỹ thuật & hợp đồng API",
            "Triển khai backend và kiểm thử tích hợp",
            "Triển khai giao diện và kiểm thử tự động",
            "Kiểm tra bảo mật, hiệu năng và cập nhật tài liệu");

    private final BoardTaskTemplateRepository templateRepository;
    private final BoardRecurringTaskRepository recurringTaskRepository;
    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final TaskRepository taskRepository;
    private final TaskChecklistItemRepository checklistRepository;
    private final TaskStatusTransitionRepository transitionRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthApi authApi;
    private final BoardAuditService auditService;
    private final TaskEventPublisher taskEventPublisher;
    private final BoardRealtimePublisher realtimePublisher;
    private final TaskLabelReader labelReader;
    private final TaskAssigneeReader assigneeReader;
    private final TaskChecklistReader checklistReader;
    private final BoardAutomationEngine automationEngine;
    private final BoardAutomationMetrics metrics;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;
    private final Clock clock;
    private final int maxTasksPerColumn;

    public BoardTaskTemplateService(
            BoardTaskTemplateRepository templateRepository,
            BoardRecurringTaskRepository recurringTaskRepository,
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            TaskRepository taskRepository,
            TaskChecklistItemRepository checklistRepository,
            TaskStatusTransitionRepository transitionRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            AuthApi authApi,
            BoardAuditService auditService,
            TaskEventPublisher taskEventPublisher,
            BoardRealtimePublisher realtimePublisher,
            TaskLabelReader labelReader,
            TaskAssigneeReader assigneeReader,
            TaskChecklistReader checklistReader,
            BoardAutomationEngine automationEngine,
            BoardAutomationMetrics metrics,
            ObjectMapper objectMapper,
            EntityManager entityManager,
            ObjectProvider<Clock> clockProvider,
            @Value("${devflow.board.tasks.max-per-column:1000}") int maxTasksPerColumn) {
        this.templateRepository = templateRepository;
        this.recurringTaskRepository = recurringTaskRepository;
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.taskRepository = taskRepository;
        this.checklistRepository = checklistRepository;
        this.transitionRepository = transitionRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.authApi = authApi;
        this.auditService = auditService;
        this.taskEventPublisher = taskEventPublisher;
        this.realtimePublisher = realtimePublisher;
        this.labelReader = labelReader;
        this.assigneeReader = assigneeReader;
        this.checklistReader = checklistReader;
        this.automationEngine = automationEngine;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.entityManager = entityManager;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.maxTasksPerColumn = maxTasksPerColumn;
    }

    public static UUID builtInTemplateId(UUID boardId, String builtInKey) {
        return UUID.nameUUIDFromBytes(("devflow:task-template:" + boardId + ":" + builtInKey)
                .getBytes(StandardCharsets.UTF_8));
    }

    @Transactional(readOnly = true, timeout = 4)
    public List<TaskTemplateResponse> listTemplates(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = requireAccessibleBoard(boardId, actorId);
        List<TaskTemplateResponse> result = new ArrayList<>();
        result.add(builtInBugTemplate(board));
        result.add(builtInFeatureTemplate(board));
        for (BoardTaskTemplateEntity custom :
                templateRepository.findByBoardIdAndBuiltInKeyIsNullOrderByCreatedAtAscIdAsc(boardId)) {
            result.add(toResponse(custom));
        }
        return result;
    }

    @Transactional(timeout = 6)
    public TaskTemplateResponse createTemplate(UUID boardId, CreateTaskTemplateRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Template data is required.");
        }
        if (templateRepository.countByBoardIdAndBuiltInKeyIsNull(boardId) >= MAX_CUSTOM_TEMPLATES_PER_BOARD) {
            throw BoardApiException.conflict("TASK_TEMPLATE_LIMIT_REACHED",
                    "A board may contain at most 30 custom task templates.");
        }

        String name = cleanRequiredName(request.name());
        ensureUniqueTemplateName(boardId, name, null);
        String descriptionTemplate = cleanDescription(request.descriptionTemplate());
        io.devflow.board.internal.entity.TaskIssueType issueType = request.defaultIssueType() == null
                ? io.devflow.board.internal.entity.TaskIssueType.TASK
                : io.devflow.board.internal.entity.TaskIssueType.valueOf(request.defaultIssueType().name());
        io.devflow.board.internal.entity.TaskPriority priority = request.defaultPriority() == null
                ? io.devflow.board.internal.entity.TaskPriority.MEDIUM
                : io.devflow.board.internal.entity.TaskPriority.valueOf(request.defaultPriority().name());
        Integer storyPoints = validateStoryPoints(request.defaultStoryPoints());
        List<String> checklistItems = cleanChecklistItems(request.checklistItems());

        BoardTaskTemplateEntity saved = templateRepository.saveAndFlush(new BoardTaskTemplateEntity(
                UUID.randomUUID(),
                boardId,
                name,
                descriptionTemplate,
                issueType,
                priority,
                storyPoints,
                serializeChecklist(checklistItems),
                null,
                actorId));
        auditService.record(actorId, "CREATE", "BOARD", boardId, board.getWorkspaceId(), List.of("taskTemplates"));
        log.info("Board task template created correlationId={} boardId={} templateId={} checklistCount={}",
                BoardRequestContext.correlationId(), boardId, saved.getId(), checklistItems.size());
        return toResponse(saved, checklistItems);
    }

    @Transactional(timeout = 6)
    public TaskTemplateResponse updateTemplate(UUID boardId, UUID templateId, PatchTaskTemplateRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (isBuiltInId(boardId, templateId)) {
            throw BoardApiException.conflict("BUILT_IN_TEMPLATE_IMMUTABLE",
                    "Built-in Bug and Feature templates cannot be edited or deleted.");
        }
        if (request == null || request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }
        BoardTaskTemplateEntity template = templateRepository.findByIdAndBoardId(templateId, boardId)
                .orElseThrow(BoardApiException::notFound);
        if (template.isBuiltIn()) {
            throw BoardApiException.conflict("BUILT_IN_TEMPLATE_IMMUTABLE",
                    "Built-in Bug and Feature templates cannot be edited or deleted.");
        }

        if (request.hasName()) {
            String name = cleanRequiredName(request.name());
            ensureUniqueTemplateName(boardId, name, templateId);
            template.setName(name);
        }
        if (request.hasDescriptionTemplate()) {
            template.setDescriptionTemplate(cleanDescription(request.descriptionTemplate()));
        }
        if (request.hasDefaultIssueType()) {
            if (request.defaultIssueType() == null) {
                throw BoardApiException.badRequest("INVALID_ISSUE_TYPE", "defaultIssueType cannot be null.");
            }
            template.setDefaultIssueType(
                    io.devflow.board.internal.entity.TaskIssueType.valueOf(request.defaultIssueType().name()));
        }
        if (request.hasDefaultPriority()) {
            if (request.defaultPriority() == null) {
                throw BoardApiException.badRequest("INVALID_PRIORITY", "defaultPriority cannot be null.");
            }
            template.setDefaultPriority(
                    io.devflow.board.internal.entity.TaskPriority.valueOf(request.defaultPriority().name()));
        }
        if (request.hasDefaultStoryPoints()) {
            template.setDefaultStoryPoints(validateStoryPoints(request.defaultStoryPoints()));
        }
        List<String> checklistItems = null;
        if (request.hasChecklistItems()) {
            checklistItems = cleanChecklistItems(request.checklistItems());
            template.setChecklistItemsJson(serializeChecklist(checklistItems));
        }

        templateRepository.flush();
        auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("taskTemplates"));
        log.info("Board task template updated correlationId={} boardId={} templateId={}",
                BoardRequestContext.correlationId(), boardId, templateId);
        return checklistItems == null ? toResponse(template) : toResponse(template, checklistItems);
    }

    @Transactional(timeout = 6)
    public void deleteTemplate(UUID boardId, UUID templateId) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (isBuiltInId(boardId, templateId)) {
            throw BoardApiException.conflict("BUILT_IN_TEMPLATE_IMMUTABLE",
                    "Built-in Bug and Feature templates cannot be edited or deleted.");
        }
        BoardTaskTemplateEntity template = templateRepository.findByIdAndBoardId(templateId, boardId)
                .orElseThrow(BoardApiException::notFound);
        if (template.isBuiltIn()) {
            throw BoardApiException.conflict("BUILT_IN_TEMPLATE_IMMUTABLE",
                    "Built-in Bug and Feature templates cannot be edited or deleted.");
        }
        recurringTaskRepository.clearTemplateReference(templateId);
        templateRepository.delete(template);
        templateRepository.flush();
        auditService.record(actorId, "DELETE", "BOARD", boardId, board.getWorkspaceId(),
                List.of("taskTemplates", "deleted"));
        log.info("Board task template deleted correlationId={} boardId={} templateId={}",
                BoardRequestContext.correlationId(), boardId, templateId);
    }

    @Transactional(timeout = 6)
    public TaskResponse createTaskFromTemplate(UUID columnId, CreateTaskFromTemplateRequest request) {
        UUID actorId = actorProvider.requireUserId();
        String kindTag = "unknown";
        try {
            UUID boardId = columnRepository.findBoardIdByColumnId(columnId)
                    .orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            ColumnEntity column = columnRepository.findByIdAndBoard_Id(columnId, boardId)
                    .orElseThrow(BoardApiException::notFound);
            if (request == null || request.getTemplateId() == null) {
                throw BoardApiException.badRequest("INVALID_TEMPLATE", "templateId is required.");
            }
            ResolvedTemplate template = resolveTemplate(board, request.getTemplateId())
                    .orElseThrow(BoardApiException::notFound);
            kindTag = template.builtIn() ? "built_in" : "custom";

            String title;
            if (request.isTitleProvided()) {
                title = request.getTitle() == null
                        ? template.name()
                        : cleanRequiredTitle(request.getTitle());
            } else {
                title = template.name();
            }
            String description = request.isDescriptionProvided()
                    ? cleanDescription(request.getDescription())
                    : template.descriptionTemplate();
            if (request.isPriorityProvided() && request.getPriority() == null) {
                throw BoardApiException.badRequest("PRIORITY_REQUIRED", "priority cannot be null.");
            }
            if (request.isIssueTypeProvided() && request.getIssueType() == null) {
                throw BoardApiException.badRequest("ISSUE_TYPE_REQUIRED", "issueType cannot be null.");
            }
            io.devflow.board.internal.entity.TaskPriority priority = request.getPriority() == null
                    ? template.defaultPriority()
                    : io.devflow.board.internal.entity.TaskPriority.valueOf(request.getPriority().name());
            io.devflow.board.internal.entity.TaskIssueType issueType = request.getIssueType() == null
                    ? template.defaultIssueType()
                    : io.devflow.board.internal.entity.TaskIssueType.valueOf(request.getIssueType().name());
            Integer storyPoints = request.isStoryPointsProvided()
                    ? validateStoryPoints(request.getStoryPoints())
                    : template.defaultStoryPoints();
            UUID assigneeId = request.getAssigneeId();
            if (assigneeId != null && !permissionService.isMember(assigneeId, board.getWorkspaceId())) {
                throw BoardApiException.invalidAssignee();
            }
            Instant dueDate = normalizeDueDate(request.getDueDate());

            TaskEntity task = createTaskWithChecklistLocked(
                    board, column, title, description, priority, issueType, storyPoints,
                    assigneeId, dueDate, template.checklistItems(), actorId);
            metrics.recordTemplateInstantiationAfterCommit(kindTag, "success");
            log.info("Task created from template correlationId={} boardId={} columnId={} taskId={} kind={} checklistCount={}",
                    BoardRequestContext.correlationId(), boardId, columnId, task.getId(), kindTag,
                    template.checklistItems().size());
            return toTaskResponse(task, board);
        } catch (BoardApiException exception) {
            metrics.recordTemplateInstantiation(kindTag, "rejected");
            throw exception;
        }
    }

    /**
     * Atomically creates a task, its initial status transition, and ordered checklist items under an
     * already-acquired Board write lock, emits domain & STOMP events, and runs {@code TASK_CREATED}
     * automation rules. Shared by template instantiation and the recurring task scheduler.
     */
    TaskEntity createTaskWithChecklistLocked(
            BoardEntity board,
            ColumnEntity column,
            String title,
            String description,
            io.devflow.board.internal.entity.TaskPriority priority,
            io.devflow.board.internal.entity.TaskIssueType issueType,
            Integer storyPoints,
            UUID assigneeId,
            Instant dueDate,
            List<String> checklistItems,
            UUID actorId) {
        List<TaskEntity> existingTasks =
                taskRepository.findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(column.getId());
        if (existingTasks.size() >= maxTasksPerColumn) {
            throw BoardApiException.conflict("TASK_LIMIT_REACHED", "The destination column is full.");
        }
        normalizePositions(existingTasks);
        String nextBacklogRank = nextTailBacklogRank(board.getId());

        TaskEntity task = new TaskEntity(column, title, existingTasks.size());
        task.setDescription(description);
        task.setPriority(priority);
        task.setIssueType(issueType);
        task.setStoryPoints(storyPoints);
        task.setAssigneeId(assigneeId);
        task.setDueDate(dueDate);
        task.setBacklogRank(nextBacklogRank);
        task = taskRepository.saveAndFlush(task);

        Instant initialOccurredAt = task.getCreatedAt() != null
                ? task.getCreatedAt()
                : clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (assigneeId != null) {
            assigneeReader.writeInitialAssignees(task.getId(), List.of(assigneeId), initialOccurredAt);
        }
        transitionRepository.save(new TaskStatusTransitionEntity(
                board.getId(), task.getId(), null, column.getStatusCategory(), initialOccurredAt));

        List<String> items = checklistItems == null ? List.of() : checklistItems;
        for (int index = 0; index < items.size(); index++) {
            checklistRepository.save(new TaskChecklistItemEntity(task.getId(), items.get(index), index, actorId));
        }
        if (!items.isEmpty()) {
            checklistRepository.flush();
        }

        List<String> changedFields = new ArrayList<>(List.of("title", "priority", "position", "columnId"));
        if (description != null) {
            changedFields.add("description");
        }
        if (assigneeId != null) {
            changedFields.add("assigneeId");
        }
        if (dueDate != null) {
            changedFields.add("dueDate");
        }
        if (storyPoints != null) {
            changedFields.add("storyPoints");
        }
        if (!items.isEmpty()) {
            changedFields.add("checklist");
        }
        auditService.record(actorId, "CREATE", "TASK", task.getId(), board.getWorkspaceId(), changedFields);
        taskEventPublisher.publishCreated(
                task.getId(), board.getId(), board.getWorkspaceId(), column.getId(), task.getDescription(), actorId);
        realtimePublisher.publish(board.getId(), BoardMutationType.CARD_CREATED,
                new BoardMutationData(task.getId(), column.getId(), null, null, null, task.getPosition(),
                        List.of(column.getId()), changedFields, List.of(BoardRefreshTarget.TASK_LISTS)),
                actorId);
        automationEngine.onTaskCreated(board, task, actorId);
        return task;
    }

    /** Resolves a built-in or custom template for the given board. */
    Optional<ResolvedTemplate> resolveTemplate(BoardEntity board, UUID templateId) {
        if (templateId == null) {
            return Optional.empty();
        }
        UUID boardId = board.getId();
        if (builtInTemplateId(boardId, BUILT_IN_BUG_KEY).equals(templateId)) {
            return Optional.of(new ResolvedTemplate(
                    templateId, BUILT_IN_BUG_NAME, BUILT_IN_BUG_DESCRIPTION,
                    io.devflow.board.internal.entity.TaskIssueType.BUG,
                    io.devflow.board.internal.entity.TaskPriority.HIGH,
                    3, BUILT_IN_BUG_CHECKLIST, true, BUILT_IN_BUG_KEY));
        }
        if (builtInTemplateId(boardId, BUILT_IN_FEATURE_KEY).equals(templateId)) {
            return Optional.of(new ResolvedTemplate(
                    templateId, BUILT_IN_FEATURE_NAME, BUILT_IN_FEATURE_DESCRIPTION,
                    io.devflow.board.internal.entity.TaskIssueType.FEATURE,
                    io.devflow.board.internal.entity.TaskPriority.MEDIUM,
                    5, BUILT_IN_FEATURE_CHECKLIST, true, BUILT_IN_FEATURE_KEY));
        }
        return templateRepository.findByIdAndBoardId(templateId, boardId)
                .map(entity -> new ResolvedTemplate(
                        entity.getId(),
                        entity.getName(),
                        entity.getDescriptionTemplate(),
                        entity.getDefaultIssueType(),
                        entity.getDefaultPriority(),
                        entity.getDefaultStoryPoints(),
                        deserializeChecklist(entity.getChecklistItemsJson()),
                        entity.isBuiltIn(),
                        entity.getBuiltInKey()));
    }

    /**
     * Ensures that if a recurring schedule references a built-in template, its deterministic row
     * exists in {@code board_task_templates} so PostgreSQL FK {@code fk_board_recurring_tasks_template}
     * is satisfied cleanly. Caller must hold the Board write lock.
     */
    ResolvedTemplate resolveAndEnsurePersistedTemplateLocked(BoardEntity board, UUID templateId) {
        ResolvedTemplate resolved = resolveTemplate(board, templateId)
                .orElseThrow(() -> BoardApiException.badRequest("INVALID_TEMPLATE",
                        "templateId must reference a template on this board."));
        if (resolved.builtIn() && templateRepository.findByIdAndBoardId(resolved.id(), board.getId()).isEmpty()) {
            templateRepository.saveAndFlush(new BoardTaskTemplateEntity(
                    resolved.id(),
                    board.getId(),
                    resolved.name(),
                    resolved.descriptionTemplate(),
                    resolved.defaultIssueType(),
                    resolved.defaultPriority(),
                    resolved.defaultStoryPoints(),
                    serializeChecklist(resolved.checklistItems()),
                    resolved.builtInKey(),
                    DeletedUser.ID));
        }
        return resolved;
    }

    private static boolean isBuiltInId(UUID boardId, UUID templateId) {
        return builtInTemplateId(boardId, BUILT_IN_BUG_KEY).equals(templateId)
                || builtInTemplateId(boardId, BUILT_IN_FEATURE_KEY).equals(templateId);
    }

    private void ensureUniqueTemplateName(UUID boardId, String name, UUID excludeId) {
        if (BUILT_IN_BUG_NAME.equalsIgnoreCase(name) || BUILT_IN_FEATURE_NAME.equalsIgnoreCase(name)) {
            throw BoardApiException.conflict("TASK_TEMPLATE_NAME_TAKEN",
                    "A task template with this name already exists on this board.");
        }
        boolean exists = excludeId == null
                ? templateRepository.existsByBoardIdAndNameIgnoreCase(boardId, name)
                : templateRepository.existsByBoardIdAndNameIgnoreCaseAndIdNot(boardId, name, excludeId);
        if (exists) {
            throw BoardApiException.conflict("TASK_TEMPLATE_NAME_TAKEN",
                    "A task template with this name already exists on this board.");
        }
    }

    private BoardEntity requireAccessibleBoard(UUID boardId, UUID actorId) {
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, board.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        requireAccessibleBoard(boardId, actorId);
        BoardEntity locked = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(locked);
        if (!permissionService.isMember(actorId, locked.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return locked;
    }

    private void requireAdminOrOwner(UUID actorId, UUID workspaceId) {
        List<WorkspaceSummary> memberships;
        try {
            memberships = authApi.findWorkspacesForUser(actorId);
        } catch (RuntimeException exception) {
            throw BoardApiException.unavailable();
        }
        if (memberships == null) {
            throw BoardApiException.unavailable();
        }
        WorkspaceSummary membership = memberships.stream()
                .filter(item -> workspaceId.equals(item.id()))
                .findFirst()
                .orElseThrow(BoardApiException::notFound);
        if (!"ADMIN".equals(membership.role()) && !"OWNER".equals(membership.role())) {
            throw BoardApiException.taskTemplateForbidden();
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static String cleanRequiredName(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "Template name is required.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (!hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "Template name must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_CODE_POINTS) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", "Template name exceeds 120 characters.");
        }
        return cleaned;
    }

    private static String cleanRequiredTitle(String raw) {
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (!hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "title must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_TITLE_CODE_POINTS) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", "title exceeds 255 characters.");
        }
        return cleaned;
    }

    private static String cleanDescription(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.codePointCount(0, raw.length()) > MAX_DESCRIPTION_CODE_POINTS) {
            throw BoardApiException.badRequest("DESCRIPTION_TOO_LONG", "description exceeds 10000 characters.");
        }
        return raw;
    }

    private static Integer validateStoryPoints(Integer storyPoints) {
        if (storyPoints == null) {
            return null;
        }
        if (!ALLOWED_STORY_POINTS.contains(storyPoints)) {
            throw BoardApiException.badRequest("INVALID_STORY_POINTS",
                    "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.");
        }
        return storyPoints;
    }

    private static List<String> cleanChecklistItems(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() > MAX_CHECKLIST_ITEMS) {
            throw BoardApiException.badRequest("TEMPLATE_CHECKLIST_LIMIT_EXCEEDED",
                    "A task template may define at most 20 checklist items.");
        }
        List<String> cleaned = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item == null) {
                throw BoardApiException.badRequest("TEMPLATE_CHECKLIST_ITEM_INVALID",
                        "Checklist items must contain visible text.");
            }
            String text = Jsoup.clean(item, Safelist.none()).strip();
            if (!hasVisibleText(text)) {
                throw BoardApiException.badRequest("TEMPLATE_CHECKLIST_ITEM_INVALID",
                        "Checklist items must contain visible text.");
            }
            if (text.codePointCount(0, text.length()) > MAX_CHECKLIST_ITEM_CODE_POINTS) {
                throw BoardApiException.badRequest("TEMPLATE_CHECKLIST_ITEM_INVALID",
                        "Checklist items must be at most 200 characters.");
            }
            cleaned.add(text);
        }
        return List.copyOf(cleaned);
    }

    private static Instant normalizeDueDate(Instant dueDate) {
        if (dueDate == null) {
            return null;
        }
        try {
            int year = dueDate.atOffset(ZoneOffset.UTC).getYear();
            if (year < 1 || year > 9999) {
                throw BoardApiException.badRequest("INVALID_DUE_DATE", "dueDate must be between years 0001 and 9999.");
            }
            return dueDate.truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeException exception) {
            throw BoardApiException.badRequest("INVALID_DUE_DATE", "dueDate is outside the supported range.");
        }
    }

    private static boolean hasVisibleText(String cleaned) {
        return Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
    }

    private String serializeChecklist(List<String> items) {
        try {
            return objectMapper.writeValueAsString(items == null ? List.of() : items);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize template checklist items", exception);
        }
    }

    private List<String> deserializeChecklist(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> parsed = objectMapper.readValue(json, STRING_LIST_TYPE);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (JsonProcessingException exception) {
            return List.of();
        }
    }

    private static TaskTemplateResponse builtInBugTemplate(BoardEntity board) {
        return new TaskTemplateResponse(
                builtInTemplateId(board.getId(), BUILT_IN_BUG_KEY),
                board.getId(),
                BUILT_IN_BUG_NAME,
                BUILT_IN_BUG_DESCRIPTION,
                TaskIssueType.BUG,
                TaskPriority.HIGH,
                3,
                BUILT_IN_BUG_CHECKLIST,
                true,
                BUILT_IN_BUG_KEY,
                null,
                board.getCreatedAt(),
                board.getUpdatedAt());
    }

    private static TaskTemplateResponse builtInFeatureTemplate(BoardEntity board) {
        return new TaskTemplateResponse(
                builtInTemplateId(board.getId(), BUILT_IN_FEATURE_KEY),
                board.getId(),
                BUILT_IN_FEATURE_NAME,
                BUILT_IN_FEATURE_DESCRIPTION,
                TaskIssueType.FEATURE,
                TaskPriority.MEDIUM,
                5,
                BUILT_IN_FEATURE_CHECKLIST,
                true,
                BUILT_IN_FEATURE_KEY,
                null,
                board.getCreatedAt(),
                board.getUpdatedAt());
    }

    private TaskTemplateResponse toResponse(BoardTaskTemplateEntity entity) {
        return toResponse(entity, deserializeChecklist(entity.getChecklistItemsJson()));
    }

    private static TaskTemplateResponse toResponse(BoardTaskTemplateEntity entity, List<String> checklistItems) {
        return new TaskTemplateResponse(
                entity.getId(),
                entity.getBoardId(),
                entity.getName(),
                entity.getDescriptionTemplate(),
                TaskIssueType.valueOf(entity.getDefaultIssueType().name()),
                TaskPriority.valueOf(entity.getDefaultPriority().name()),
                entity.getDefaultStoryPoints(),
                checklistItems,
                entity.isBuiltIn(),
                entity.getBuiltInKey(),
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private TaskResponse toTaskResponse(TaskEntity task, BoardEntity board) {
        ColumnEntity column = task.getColumn();
        TaskChecklistReader.Progress progress = checklistReader.progressForTask(task.getId());
        return new TaskResponse(
                task.getId(),
                task.getTaskKey(),
                column.getId(),
                board.getId(),
                board.getWorkspaceId(),
                task.getTitle(),
                task.getDescription(),
                TaskPriority.valueOf(task.getPriority().name()),
                task.getAssigneeId(),
                task.getDueDate(),
                task.getPosition(),
                ColumnStatusCategory.valueOf(column.getStatusCategory().name()),
                task.getCreatedAt(),
                task.getUpdatedAt(),
                task.getVersion(),
                task.isArchived(),
                task.getArchivedAt(),
                task.getArchivedBy(),
                labelReader.labelsForTask(task.getId()),
                task.getIssueType() == null ? TaskIssueType.TASK : TaskIssueType.valueOf(task.getIssueType().name()),
                task.getStoryPoints(),
                0,
                false,
                progress.completed(),
                progress.total(),
                0,
                task.getSprintId(),
                task.getBacklogRank());
    }

    private String nextTailBacklogRank(UUID boardId) {
        String maxRank = taskRepository.findMaxActiveBacklogRankByBoardId(boardId).orElse(null);
        var candidate = LexoRankUtil.tryBetween(maxRank, null);
        if (candidate.isPresent()) {
            return candidate.get();
        }
        List<TaskEntity> backlog = taskRepository.findActiveBacklogByBoardId(boardId);
        List<String> fresh = LexoRankUtil.generateInitialRanks(backlog.size() + 1);
        for (int i = 0; i < backlog.size(); i++) {
            backlog.get(i).setBacklogRank(fresh.get(i));
        }
        return fresh.get(backlog.size());
    }

    private static void normalizePositions(List<TaskEntity> tasks) {
        for (int index = 0; index < tasks.size(); index++) {
            tasks.get(index).setPosition(index);
        }
    }

    record ResolvedTemplate(
            UUID id,
            String name,
            String descriptionTemplate,
            io.devflow.board.internal.entity.TaskIssueType defaultIssueType,
            io.devflow.board.internal.entity.TaskPriority defaultPriority,
            Integer defaultStoryPoints,
            List<String> checklistItems,
            boolean builtIn,
            String builtInKey) {
    }
}
