package io.devflow.board.internal;

import io.devflow.board.api.AssignSprintTasksRequest;
import io.devflow.board.api.BacklogTaskItem;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.CompleteSprintRequest;
import io.devflow.board.api.CompleteSprintResponse;
import io.devflow.board.api.CreateSprintRequest;
import io.devflow.board.api.SprintResponse;
import io.devflow.board.api.SprintUnfinishedAction;
import io.devflow.board.api.StartSprintRequest;
import io.devflow.board.internal.dto.PatchSprintRequest;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.SprintEntity;
import io.devflow.board.internal.entity.SprintStatus;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * Board sprint CRUD, task assignment, and lifecycle transitions ({@code PLANNED -> ACTIVE -> COMPLETED}).
 *
 * <p>All writes serialize on the Board {@code FOR UPDATE} row lock; single-active-sprint uniqueness is
 * enforced both in service logic and by PostgreSQL's partial unique index {@code uq_sprints_one_active_per_board}.
 */
@Service
public class SprintService {

    private static final Logger log = LoggerFactory.getLogger(SprintService.class);
    private static final int MAX_NAME_CODE_POINTS = 120;
    private static final int MAX_GOAL_CODE_POINTS = 1_000;
    private static final int DEFAULT_SPRINT_DAYS = 14;
    private static final int MAX_SPRINTS_PER_BOARD = 500;

    private final BoardRepository boardRepository;
    private final SprintRepository sprintRepository;
    private final TaskRepository taskRepository;
    private final BacklogTaskAssembler taskAssembler;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final EntityManager entityManager;
    private final TransactionTemplate readTx;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final Clock clock;

    public SprintService(
            BoardRepository boardRepository,
            SprintRepository sprintRepository,
            TaskRepository taskRepository,
            BacklogTaskAssembler taskAssembler,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            EntityManager entityManager,
            PlatformTransactionManager transactionManager,
            ObjectProvider<MeterRegistry> meterRegistryProvider,
            ObjectProvider<Clock> clockProvider) {
        this.boardRepository = boardRepository;
        this.sprintRepository = sprintRepository;
        this.taskRepository = taskRepository;
        this.taskAssembler = taskAssembler;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.entityManager = entityManager;
        this.meterRegistryProvider = meterRegistryProvider;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.readTx.setTimeout(5);
    }

    public List<SprintResponse> listSprints(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);

        return readTx.execute(ignored -> {
            List<SprintEntity> sprints = sprintRepository.findByBoardIdOrderByCreatedAtAscIdAsc(boardId);
            if (sprints.isEmpty()) {
                return List.of();
            }
            List<UUID> sprintIds = sprints.stream().map(SprintEntity::getId).toList();
            List<TaskEntity> allSprintTasks = taskRepository.findActiveByBoardIdAndSprintIdIn(boardId, sprintIds);
            List<BacklogTaskItem> assembled = taskAssembler.toItems(allSprintTasks);
            Map<UUID, List<BacklogTaskItem>> tasksBySprint = new LinkedHashMap<>();
            for (BacklogTaskItem item : assembled) {
                if (item.sprintId() != null) {
                    tasksBySprint.computeIfAbsent(item.sprintId(), k -> new ArrayList<>()).add(item);
                }
            }

            return sprints.stream()
                    .sorted(Comparator
                            .comparingInt((SprintEntity s) -> statusSortOrder(s.getStatus()))
                            .thenComparing(SprintEntity::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(SprintEntity::getId))
                    .map(sprint -> toResponse(sprint, tasksBySprint.getOrDefault(sprint.getId(), List.of())))
                    .toList();
        });
    }

    @Transactional(timeout = 6)
    public SprintResponse createSprint(UUID boardId, CreateSprintRequest request) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            if (request == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Sprint data is required.");
            }
            String name = cleanRequiredName(request.name());
            String goal = cleanGoal(request.goal());
            validateDateRange(request.startDate(), request.endDate());

            if (sprintRepository.countByBoardId(boardId) >= MAX_SPRINTS_PER_BOARD) {
                throw BoardApiException.conflict("SPRINT_LIMIT_REACHED", "A board may contain at most 500 sprints.");
            }

            SprintEntity sprint = new SprintEntity(boardId, name, goal, request.startDate(), request.endDate(), actorId);
            sprint = sprintRepository.saveAndFlush(sprint);

            auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("sprints"));
            publishSprintMutation(boardId, List.of(), List.of("sprints"),
                    List.of(BoardRefreshTarget.SPRINTS), actorId);
            log.info("Created sprint sprintId={} boardId={}", sprint.getId(), boardId);
            return toResponse(sprint, List.of());
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordSprintMetric("create", outcome);
        }
    }

    @Transactional(timeout = 6)
    public SprintResponse updateSprint(UUID sprintId, PatchSprintRequest request) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            UUID boardId = sprintRepository.findBoardIdBySprintId(sprintId)
                    .orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            SprintEntity sprint = requireFreshSprint(sprintId, boardId);

            if (request == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Sprint patch data is required.");
            }
            if (!request.unknownFields().isEmpty()) {
                throw BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
            }
            if (request.suppliedFields().isEmpty()) {
                throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
            }
            if (sprint.getStatus() == SprintStatus.COMPLETED) {
                throw BoardApiException.conflict("INVALID_SPRINT_STATE", "Completed sprints cannot be edited.");
            }

            String nextName = sprint.getName();
            String nextGoal = sprint.getGoal();
            LocalDate nextStart = sprint.getStartDate();
            LocalDate nextEnd = sprint.getEndDate();
            List<String> changedFields = new ArrayList<>();

            if (request.hasName()) {
                nextName = cleanRequiredName(request.name());
                if (!Objects.equals(nextName, sprint.getName())) {
                    sprint.setName(nextName);
                    changedFields.add("name");
                }
            }
            if (request.hasGoal()) {
                nextGoal = cleanGoal(request.goal());
                if (!Objects.equals(nextGoal, sprint.getGoal())) {
                    sprint.setGoal(nextGoal);
                    changedFields.add("goal");
                }
            }
            if (request.hasStartDate()) {
                nextStart = request.startDate();
            }
            if (request.hasEndDate()) {
                nextEnd = request.endDate();
            }
            if (sprint.getStatus() == SprintStatus.ACTIVE && (nextStart == null || nextEnd == null)) {
                throw BoardApiException.badRequest("INVALID_DATE_RANGE",
                        "Active sprints must retain both startDate and endDate.");
            }
            validateDateRange(nextStart, nextEnd);
            if (!Objects.equals(nextStart, sprint.getStartDate())) {
                sprint.setStartDate(nextStart);
                changedFields.add("startDate");
            }
            if (!Objects.equals(nextEnd, sprint.getEndDate())) {
                sprint.setEndDate(nextEnd);
                changedFields.add("endDate");
            }

            if (!changedFields.isEmpty()) {
                sprintRepository.flush();
                auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("sprints"));
                publishSprintMutation(boardId, List.of(), List.of("sprints"),
                        List.of(BoardRefreshTarget.SPRINTS), actorId);
            }
            return buildSprintResponse(boardId, sprint);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordSprintMetric("update", outcome);
        }
    }

    @Transactional(timeout = 6)
    public SprintResponse assignTasks(UUID sprintId, AssignSprintTasksRequest request) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            UUID boardId = sprintRepository.findBoardIdBySprintId(sprintId)
                    .orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            SprintEntity sprint = requireFreshSprint(sprintId, boardId);
            if (sprint.getStatus() == SprintStatus.COMPLETED) {
                throw BoardApiException.conflict("INVALID_SPRINT_STATE",
                        "Tasks cannot be assigned to a completed sprint.");
            }
            if (request == null || request.taskIds() == null || request.taskIds().isEmpty()) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "taskIds must not be empty.");
            }
            Set<UUID> requestedIds = new LinkedHashSet<>(request.taskIds());
            List<TaskEntity> tasks = taskRepository.findAllByBoardIdAndIdIn(boardId, requestedIds);
            if (tasks.size() != requestedIds.size()) {
                throw BoardApiException.notFound();
            }

            for (TaskEntity task : tasks) {
                if (task.isArchived()) {
                    throw BoardApiException.conflict("TASK_ARCHIVED", "Restore archived cards before adding to a sprint.");
                }
            }

            Set<UUID> sourceSprintIds = tasks.stream()
                    .map(TaskEntity::getSprintId)
                    .filter(id -> id != null && !id.equals(sprintId))
                    .collect(Collectors.toSet());
            if (!sourceSprintIds.isEmpty()) {
                boolean anyCompleted = sprintRepository.findAllById(sourceSprintIds).stream()
                        .anyMatch(source -> source.getStatus() == SprintStatus.COMPLETED);
                if (anyCompleted) {
                    throw BoardApiException.conflict("INVALID_SPRINT_STATE",
                            "Tasks from a completed sprint cannot be reassigned.");
                }
            }

            Set<UUID> affectedColumns = new LinkedHashSet<>();
            boolean changed = false;
            for (TaskEntity task : tasks) {
                if (!sprintId.equals(task.getSprintId())) {
                    task.setSprintId(sprintId);
                    affectedColumns.add(task.getColumn().getId());
                    changed = true;
                }
            }

            if (changed) {
                taskRepository.flush();
                auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("sprints"));
                publishSprintMutation(boardId, List.copyOf(affectedColumns), List.of("sprints", "sprintId"),
                        List.of(BoardRefreshTarget.SPRINTS, BoardRefreshTarget.BACKLOG, BoardRefreshTarget.TASK_LISTS),
                        actorId);
            }
            return buildSprintResponse(boardId, sprint);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordSprintMetric("assign_tasks", outcome);
        }
    }

    @Transactional(timeout = 6)
    public SprintResponse removeTasks(UUID sprintId, List<UUID> taskIds) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            UUID boardId = sprintRepository.findBoardIdBySprintId(sprintId)
                    .orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            SprintEntity sprint = requireFreshSprint(sprintId, boardId);
            if (sprint.getStatus() == SprintStatus.COMPLETED) {
                throw BoardApiException.conflict("INVALID_SPRINT_STATE",
                        "Tasks cannot be removed from a completed sprint.");
            }
            if (taskIds == null || taskIds.isEmpty()) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "taskIds must not be empty.");
            }
            Set<UUID> requestedIds = new LinkedHashSet<>(taskIds);
            List<TaskEntity> tasks = taskRepository.findAllByBoardIdAndIdIn(boardId, requestedIds);
            if (tasks.size() != requestedIds.size()) {
                throw BoardApiException.notFound();
            }

            List<TaskEntity> toMoveBack = new ArrayList<>();
            Set<UUID> sourceSprintIds = tasks.stream()
                    .map(TaskEntity::getSprintId)
                    .filter(id -> id != null && !id.equals(sprintId))
                    .collect(Collectors.toSet());
            if (!sourceSprintIds.isEmpty()) {
                boolean anyCompleted = sprintRepository.findAllById(sourceSprintIds).stream()
                        .anyMatch(source -> source.getStatus() == SprintStatus.COMPLETED);
                if (anyCompleted) {
                    throw BoardApiException.conflict("INVALID_SPRINT_STATE",
                            "Tasks from a completed sprint cannot be reassigned.");
                }
            }

            Set<UUID> affectedColumns = new LinkedHashSet<>();
            for (TaskEntity task : tasks) {
                if (task.isArchived()) {
                    throw BoardApiException.conflict("TASK_ARCHIVED", "Restore archived cards before changing sprint membership.");
                }
                if (sprintId.equals(task.getSprintId())) {
                    toMoveBack.add(task);
                    affectedColumns.add(task.getColumn().getId());
                }
            }

            if (!toMoveBack.isEmpty()) {
                moveTasksToBacklogTail(boardId, toMoveBack);
                taskRepository.flush();
                auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("sprints"));
                publishSprintMutation(boardId, List.copyOf(affectedColumns), List.of("sprints", "sprintId"),
                        List.of(BoardRefreshTarget.SPRINTS, BoardRefreshTarget.BACKLOG, BoardRefreshTarget.TASK_LISTS),
                        actorId);
            }
            return buildSprintResponse(boardId, sprint);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordSprintMetric("remove_tasks", outcome);
        }
    }

    @Transactional(timeout = 6)
    public SprintResponse startSprint(UUID sprintId, StartSprintRequest request) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            UUID boardId = sprintRepository.findBoardIdBySprintId(sprintId)
                    .orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            SprintEntity sprint = requireFreshSprint(sprintId, boardId);

            if (sprint.getStatus() != SprintStatus.PLANNED) {
                throw BoardApiException.conflict("INVALID_SPRINT_STATE",
                        "Only a planned sprint can be started.");
            }
            if (sprintRepository.existsByBoardIdAndStatus(boardId, SprintStatus.ACTIVE)) {
                throw BoardApiException.conflict("ACTIVE_SPRINT_EXISTS",
                        "This board already has an active sprint. Complete it before starting another.");
            }

            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();

            LocalDate startDate = request != null && request.startDate() != null
                    ? request.startDate()
                    : (sprint.getStartDate() != null ? sprint.getStartDate() : today);
            LocalDate endDate = request != null && request.endDate() != null
                    ? request.endDate()
                    : (sprint.getEndDate() != null ? sprint.getEndDate() : startDate.plusDays(DEFAULT_SPRINT_DAYS - 1L));
            validateDateRange(startDate, endDate);

            if (request != null && request.goal() != null) {
                sprint.setGoal(cleanGoal(request.goal()));
            }
            sprint.setStartDate(startDate);
            sprint.setEndDate(endDate);
            sprint.setStatus(SprintStatus.ACTIVE);
            sprint.setStartedAt(now);
            sprintRepository.saveAndFlush(sprint);

            auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("sprints"));
            publishSprintMutation(boardId, List.of(), List.of("sprints"),
                    List.of(BoardRefreshTarget.SPRINTS), actorId);
            log.info("Started sprint sprintId={} boardId={}", sprintId, boardId);
            return buildSprintResponse(boardId, sprint);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordSprintMetric("start", outcome);
        }
    }

    @Transactional(timeout = 6)
    public CompleteSprintResponse completeSprint(UUID sprintId, CompleteSprintRequest request) {
        String outcome = "success";
        try {
            UUID actorId = actorProvider.requireUserId();
            UUID boardId = sprintRepository.findBoardIdBySprintId(sprintId)
                    .orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            SprintEntity sprint = requireFreshSprint(sprintId, boardId);

            if (sprint.getStatus() != SprintStatus.ACTIVE) {
                throw BoardApiException.conflict("INVALID_SPRINT_STATE",
                        "Only an active sprint can be completed.");
            }
            if (request == null || request.unfinishedAction() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "unfinishedAction is required.");
            }

            SprintUnfinishedAction action = request.unfinishedAction();
            UUID targetSprintId = request.targetSprintId();
            if (action == SprintUnfinishedAction.MOVE_TO_BACKLOG) {
                if (targetSprintId != null) {
                    throw BoardApiException.badRequest("INVALID_TARGET_SPRINT",
                            "targetSprintId must be omitted when moving unfinished tasks to backlog.");
                }
            } else if (action == SprintUnfinishedAction.MOVE_TO_NEXT_SPRINT) {
                if (targetSprintId == null) {
                    throw BoardApiException.badRequest("TARGET_SPRINT_REQUIRED",
                            "targetSprintId is required when moving unfinished tasks to the next sprint.");
                }
                if (targetSprintId.equals(sprintId)) {
                    throw BoardApiException.badRequest("INVALID_TARGET_SPRINT",
                            "targetSprintId cannot reference the sprint being completed.");
                }
                SprintEntity targetSprint = sprintRepository.findByIdAndBoardId(targetSprintId, boardId)
                        .orElseThrow(BoardApiException::notFound);
                entityManager.refresh(targetSprint);
                if (targetSprint.getStatus() != SprintStatus.PLANNED) {
                    throw BoardApiException.conflict("INVALID_TARGET_SPRINT",
                            "targetSprintId must reference a PLANNED sprint on the same board.");
                }
            }

            List<TaskEntity> sprintTasks = taskRepository.findActiveByBoardIdAndSprintId(boardId, sprintId);
            List<TaskEntity> doneTasks = new ArrayList<>();
            List<TaskEntity> unfinishedTasks = new ArrayList<>();
            Set<UUID> affectedColumns = new LinkedHashSet<>();

            for (TaskEntity task : sprintTasks) {
                if (task.getColumn().getStatusCategory() == StatusCategory.DONE) {
                    doneTasks.add(task);
                } else {
                    unfinishedTasks.add(task);
                    affectedColumns.add(task.getColumn().getId());
                }
            }

            int completedPoints = sumPoints(doneTasks);
            int movedPoints = sumPoints(unfinishedTasks);

            if (!unfinishedTasks.isEmpty()) {
                if (action == SprintUnfinishedAction.MOVE_TO_BACKLOG) {
                    moveTasksToBacklogTail(boardId, unfinishedTasks);
                } else {
                    for (TaskEntity task : unfinishedTasks) {
                        task.setSprintId(targetSprintId);
                    }
                }
            }

            sprint.setStatus(SprintStatus.COMPLETED);
            sprint.setCompletedAt(clock.instant().truncatedTo(ChronoUnit.MICROS));
            sprintRepository.saveAndFlush(sprint);
            taskRepository.flush();

            auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(), List.of("sprints"));
            List<BoardRefreshTarget> refreshTargets = affectedColumns.isEmpty()
                    ? List.of(BoardRefreshTarget.SPRINTS, BoardRefreshTarget.BACKLOG)
                    : List.of(BoardRefreshTarget.SPRINTS, BoardRefreshTarget.BACKLOG, BoardRefreshTarget.TASK_LISTS);
            publishSprintMutation(boardId, List.copyOf(affectedColumns), List.of("sprints", "sprintId"),
                    refreshTargets, actorId);
            log.info("Completed sprint sprintId={} boardId={} done={} moved={} action={}",
                    sprintId, boardId, doneTasks.size(), unfinishedTasks.size(), action);

            SprintResponse completedSprintResponse = toResponse(sprint, taskAssembler.toItems(doneTasks));
            return new CompleteSprintResponse(
                    completedSprintResponse,
                    doneTasks.size(),
                    completedPoints,
                    unfinishedTasks.size(),
                    movedPoints,
                    action,
                    targetSprintId);
        } catch (BoardApiException ex) {
            outcome = outcomeFor(ex);
            throw ex;
        } finally {
            recordSprintMetric("complete", outcome);
        }
    }

    private void moveTasksToBacklogTail(UUID boardId, List<TaskEntity> tasksToMove) {
        String currentTail = taskRepository.findMaxActiveBacklogRankByBoardId(boardId).orElse(null);
        boolean needRebalance = false;
        List<String> assigned = new ArrayList<>(tasksToMove.size());

        String cursor = currentTail;
        for (int i = 0; i < tasksToMove.size(); i++) {
            Optional<String> next = LexoRankUtil.tryBetween(cursor, null);
            if (next.isEmpty()) {
                needRebalance = true;
                break;
            }
            cursor = next.get();
            assigned.add(cursor);
        }

        if (!needRebalance) {
            for (int i = 0; i < tasksToMove.size(); i++) {
                TaskEntity task = tasksToMove.get(i);
                task.setSprintId(null);
                task.setBacklogRank(assigned.get(i));
            }
            return;
        }

        List<TaskEntity> existingBacklog = taskRepository.findActiveBacklogByBoardId(boardId);
        List<TaskEntity> combined = new ArrayList<>(existingBacklog.size() + tasksToMove.size());
        combined.addAll(existingBacklog);
        for (TaskEntity task : tasksToMove) {
            task.setSprintId(null);
            combined.add(task);
        }
        List<String> fresh = LexoRankUtil.generateInitialRanks(combined.size());
        for (int i = 0; i < combined.size(); i++) {
            combined.get(i).setBacklogRank(fresh.get(i));
        }
    }

    private SprintResponse buildSprintResponse(UUID boardId, SprintEntity sprint) {
        List<TaskEntity> tasks = taskRepository.findActiveByBoardIdAndSprintId(boardId, sprint.getId());
        return toResponse(sprint, taskAssembler.toItems(tasks));
    }

    private static SprintResponse toResponse(SprintEntity sprint, List<BacklogTaskItem> items) {
        int totalTasks = items.size();
        int doneTasks = 0;
        int totalPoints = 0;
        int donePoints = 0;
        for (BacklogTaskItem item : items) {
            int pts = item.storyPoints() == null ? 0 : item.storyPoints();
            totalPoints += pts;
            if (item.statusCategory() == io.devflow.board.api.ColumnStatusCategory.DONE) {
                doneTasks++;
                donePoints += pts;
            }
        }
        return new SprintResponse(
                sprint.getId(),
                sprint.getBoardId(),
                sprint.getName(),
                sprint.getGoal(),
                io.devflow.board.api.SprintStatus.valueOf(sprint.getStatus().name()),
                sprint.getStartDate(),
                sprint.getEndDate(),
                sprint.getStartedAt(),
                sprint.getCompletedAt(),
                sprint.getCreatedBy(),
                sprint.getCreatedAt(),
                sprint.getUpdatedAt(),
                totalTasks,
                doneTasks,
                totalPoints,
                donePoints,
                items);
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId)
                .orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(board);
        requireMember(actorId, board.getWorkspaceId());
        return board;
    }

    private SprintEntity requireFreshSprint(UUID sprintId, UUID boardId) {
        SprintEntity sprint = sprintRepository.findByIdAndBoardId(sprintId, boardId)
                .orElseThrow(BoardApiException::notFound);
        entityManager.refresh(sprint);
        return sprint;
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    private static void requireActiveBoard(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static String cleanRequiredName(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "name is required.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (!StringUtils.hasText(cleaned)) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "name must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_CODE_POINTS) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", "name must be at most 120 characters.");
        }
        return cleaned;
    }

    private static String cleanGoal(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_GOAL_CODE_POINTS) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", "goal must be at most 1000 characters.");
        }
        return cleaned;
    }

    private static void validateDateRange(LocalDate startDate, LocalDate endDate) {
        if (startDate != null && (startDate.getYear() < 1 || startDate.getYear() > 9999)) {
            throw BoardApiException.badRequest("INVALID_DATE_RANGE", "startDate year must be between 0001 and 9999.");
        }
        if (endDate != null && (endDate.getYear() < 1 || endDate.getYear() > 9999)) {
            throw BoardApiException.badRequest("INVALID_DATE_RANGE", "endDate year must be between 0001 and 9999.");
        }
        if (startDate != null && endDate != null) {
            if (endDate.isBefore(startDate)) {
                throw BoardApiException.badRequest("INVALID_DATE_RANGE", "endDate must be on or after startDate.");
            }
            if (ChronoUnit.DAYS.between(startDate, endDate) > 365) {
                throw BoardApiException.badRequest("INVALID_DATE_RANGE", "Sprint duration must not exceed 365 days.");
            }
        }
    }

    private static int sumPoints(List<TaskEntity> tasks) {
        return tasks.stream().mapToInt(t -> t.getStoryPoints() == null ? 0 : t.getStoryPoints()).sum();
    }

    private static int statusSortOrder(SprintStatus status) {
        return switch (status) {
            case ACTIVE -> 0;
            case PLANNED -> 1;
            case COMPLETED -> 2;
        };
    }

    private void publishSprintMutation(
            UUID boardId,
            List<UUID> affectedColumns,
            List<String> changedFields,
            List<BoardRefreshTarget> refresh,
            UUID actorId) {
        realtimePublisher.publish(boardId, BoardMutationType.SPRINT_UPDATED,
                new BoardMutationData(null, null, null, null, null, null,
                        affectedColumns, changedFields, refresh),
                actorId);
    }

    private static String outcomeFor(BoardApiException ex) {
        return switch (ex.status().value()) {
            case 400 -> "invalid";
            case 401, 403, 404 -> "denied";
            case 409 -> "conflict";
            case 429 -> "rate_limited";
            default -> "error";
        };
    }

    private void recordSprintMetric(String action, String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.sprints", "action", action, "outcome", outcome).increment();
            }
        } catch (RuntimeException ignored) {
            // Metrics failures must never fail sprint writes.
        }
    }
}
