package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.AssignSprintTasksRequest;
import io.devflow.board.api.CreateChecklistItemRequest;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.PlannedTasksRequest;
import io.devflow.board.api.PlannedTasksResponse;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.TaskResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardPlanReceiptEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardPlanReceiptRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.SprintRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates the tasks of a reviewed plan in one transaction, with the same services as single tasks. */
@Service
public class PlannedTasksService {

    private static final Logger log = LoggerFactory.getLogger(PlannedTasksService.class);

    private final TaskManagementService taskService;
    private final SprintService sprintService;
    private final TaskChecklistService checklistService;
    private final BoardPlanReceiptRepository receiptRepository;
    private final TaskRepository taskRepository;
    private final ColumnRepository columnRepository;
    private final SprintRepository sprintRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public PlannedTasksService(
            TaskManagementService taskService,
            SprintService sprintService,
            TaskChecklistService checklistService,
            BoardPlanReceiptRepository receiptRepository,
            TaskRepository taskRepository,
            ColumnRepository columnRepository,
            SprintRepository sprintRepository,
            AuthenticatedActorProvider actorProvider,
            EntityManager entityManager,
            ObjectMapper objectMapper,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.taskService = taskService;
        this.sprintService = sprintService;
        this.checklistService = checklistService;
        this.receiptRepository = receiptRepository;
        this.taskRepository = taskRepository;
        this.columnRepository = columnRepository;
        this.sprintRepository = sprintRepository;
        this.actorProvider = actorProvider;
        this.entityManager = entityManager;
        this.objectMapper = objectMapper;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    @Transactional(timeout = 6)
    public PlannedTasksResponse create(UUID boardId, PlannedTasksRequest request) {
        UUID actorId = actorProvider.requireUserId();
        // The board lock makes a concurrent retry wait here until it can see the receipt of the first request.
        BoardEntity board = taskService.lockAccessibleBoard(boardId, actorId);
        String fingerprint = fingerprint(request);
        // Before any check of the current state: a refused retry would make the client create the tasks again.
        var receiptId = new BoardPlanReceiptEntity.Id(boardId, actorId, request.planId());
        var receipt = receiptRepository.findById(receiptId);
        if (receipt.isPresent()) {
            if (!receipt.get().getFingerprint().equals(fingerprint)) {
                throw BoardApiException.conflict("PLAN_CONFLICT", "This plan was already saved with other content.");
            }
            return new PlannedTasksResponse(true, existingTasks(boardId, receipt.get().getTaskIds()));
        }
        TaskManagementService.requireActive(board);
        // createTask takes the board from the column, so a column of another board must stop here.
        if (columnRepository.findByIdAndBoard_Id(request.columnId(), boardId).isEmpty()) {
            throw BoardApiException.notFound();
        }

        List<PlannedTasksResponse.Task> created = new ArrayList<>();
        forEachTask(request, (index, task) -> created.add(createTask(request.columnId(), task)));
        // createTask loads every card of the column. Without them each checklist item costs a fraction of the time.
        entityManager.flush();
        entityManager.clear();
        forEachTask(request, (index, task) -> addDetails(boardId, created.get(index).id(), task));

        receiptRepository.save(new BoardPlanReceiptEntity(receiptId, fingerprint,
                created.stream().map(PlannedTasksResponse.Task::id).toList(), Instant.now()));
        recordPlanCounters(request, created.size());
        log.info("Planned tasks created correlationId={} boardId={} tasks={}",
                BoardRequestContext.correlationId(), boardId, created.size());
        return new PlannedTasksResponse(false, created);
    }

    private void recordPlanCounters(PlannedTasksRequest request, int created) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry == null) return;
            int edited = request.edited() == null ? 0 : request.edited();
            int proposed = request.proposed() == null ? created : request.proposed();
            registry.counter("devflow.board.planned_tasks", "result", "created").increment(created);
            registry.counter("devflow.board.planned_tasks", "result", "edited").increment(edited);
            registry.counter("devflow.board.planned_tasks", "result", "dropped")
                    .increment(Math.max(0, proposed - created));
        } catch (RuntimeException failure) {
            log.warn("Planned task counters failed correlationId={} exceptionType={}",
                    BoardRequestContext.correlationId(), failure.getClass().getSimpleName());
        }
    }

    /** A refusal names the task by its place in the request. */
    private static void forEachTask(PlannedTasksRequest request, BiConsumer<Integer, PlannedTasksRequest.Task> step) {
        for (int index = 0; index < request.tasks().size(); index++) {
            try {
                step.accept(index, request.tasks().get(index));
            } catch (BoardApiException refused) {
                throw refused.at("tasks[" + index + "]");
            }
        }
    }

    private PlannedTasksResponse.Task createTask(UUID columnId, PlannedTasksRequest.Task planned) {
        var request = new CreateTaskRequest();
        request.setTitle(planned.title());
        request.setDescription(blankToNull(planned.description()));
        request.setPriority(priority(planned));
        request.setAssigneeId(planned.assigneeId());
        request.setDueDate(planned.dueDate());
        if (planned.storyPoints() != null) {
            request.setStoryPoints(planned.storyPoints());
        }
        TaskResponse task = taskService.createTask(columnId, request);
        return new PlannedTasksResponse.Task(task.id(), task.taskKey(), task.title());
    }

    private void addDetails(UUID boardId, UUID taskId, PlannedTasksRequest.Task planned) {
        if (planned.sprintId() != null) {
            // Checked here so that a foreign sprint never makes the sprint service lock another board.
            if (sprintRepository.findByIdAndBoardId(planned.sprintId(), boardId).isEmpty()) {
                throw BoardApiException.notFound();
            }
            sprintService.assignTasks(planned.sprintId(), new AssignSprintTasksRequest(List.of(taskId)));
        }
        for (String title : checklist(planned)) {
            checklistService.createItem(taskId, new CreateChecklistItemRequest(title));
        }
    }

    private List<PlannedTasksResponse.Task> existingTasks(UUID boardId, List<UUID> taskIds) {
        Map<UUID, TaskEntity> existing = taskRepository.findAllByBoardIdAndIdIn(boardId, taskIds).stream()
                .collect(Collectors.toMap(TaskEntity::getId, Function.identity()));
        return taskIds.stream().map(existing::get).filter(Objects::nonNull)
                .map(task -> new PlannedTasksResponse.Task(task.getId(), task.getTaskKey(), task.getTitle())).toList();
    }

    /** SHA-256 of what would be stored, so that a retry may differ in spaces or absent defaults. */
    private String fingerprint(PlannedTasksRequest request) {
        var tasks = request.tasks().stream().map(task -> new PlannedTasksRequest.Task(
                PlainText.singleLine(task.title()), blankToNull(task.description()), priority(task),
                task.assigneeId(), task.dueDate() == null ? null : task.dueDate().truncatedTo(ChronoUnit.MICROS),
                task.sprintId(), task.storyPoints(),
                checklist(task).stream().map(PlainText::singleLine).toList())).toList();
        try {
            byte[] content = objectMapper.writeValueAsBytes(
                    new Fingerprint(request.planId(), request.columnId(), tasks));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (JsonProcessingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("The plan could not be hashed", exception);
        }
    }

    private record Fingerprint(UUID planId, UUID columnId, List<PlannedTasksRequest.Task> tasks) {
    }

    private static TaskPriority priority(PlannedTasksRequest.Task task) {
        return task.priority() == null ? TaskPriority.MEDIUM : task.priority();
    }

    private static List<String> checklist(PlannedTasksRequest.Task task) {
        return task.checklist() == null ? List.of() : task.checklist();
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text;
    }
}
