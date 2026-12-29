package io.devflow.board.internal;

import io.devflow.board.api.AssignSprintTasksRequest;
import io.devflow.board.api.CompleteSprintRequest;
import io.devflow.board.api.CompleteSprintResponse;
import io.devflow.board.api.CreateSprintRequest;
import io.devflow.board.api.SprintResponse;
import io.devflow.board.api.StartSprintRequest;
import io.devflow.board.internal.dto.PatchSprintRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated sprint planning, assignment, and lifecycle endpoints. */
@RestController
@RequestMapping("/api/v1")
public class SprintController {

    private final SprintService sprintService;
    private final TaskMutationRequestGuard mutationGuard;

    public SprintController(SprintService sprintService, TaskMutationRequestGuard mutationGuard) {
        this.sprintService = sprintService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/boards/{boardId}/sprints")
    public List<SprintResponse> listSprints(@PathVariable("boardId") UUID boardId) {
        return sprintService.listSprints(boardId);
    }

    @PostMapping("/boards/{boardId}/sprints")
    public ResponseEntity<SprintResponse> createSprint(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateSprintRequest request) {
        mutationGuard.authorizeMutation();
        SprintResponse created = sprintService.createSprint(boardId, request);
        return ResponseEntity.created(URI.create("/api/v1/sprints/" + created.id())).body(created);
    }

    @PatchMapping("/sprints/{sprintId}")
    public SprintResponse updateSprint(
            @PathVariable("sprintId") UUID sprintId,
            @RequestBody PatchSprintRequest request) {
        mutationGuard.authorizeMutation();
        return sprintService.updateSprint(sprintId, request);
    }

    @PostMapping("/sprints/{sprintId}/tasks")
    public SprintResponse assignTasks(
            @PathVariable("sprintId") UUID sprintId,
            @Valid @RequestBody AssignSprintTasksRequest request) {
        mutationGuard.authorizeMutation();
        return sprintService.assignTasks(sprintId, request);
    }

    @DeleteMapping("/sprints/{sprintId}/tasks")
    public SprintResponse removeTasks(
            @PathVariable("sprintId") UUID sprintId,
            @Valid @RequestBody AssignSprintTasksRequest request) {
        mutationGuard.authorizeMutation();
        return sprintService.removeTasks(sprintId, request.taskIds());
    }

    @DeleteMapping("/sprints/{sprintId}/tasks/{taskId}")
    public SprintResponse removeSingleTask(
            @PathVariable("sprintId") UUID sprintId,
            @PathVariable("taskId") UUID taskId) {
        mutationGuard.authorizeMutation();
        return sprintService.removeTasks(sprintId, List.of(taskId));
    }

    @PostMapping("/sprints/{sprintId}/start")
    public SprintResponse startSprint(
            @PathVariable("sprintId") UUID sprintId,
            @Valid @RequestBody(required = false) StartSprintRequest request) {
        mutationGuard.authorizeMutation();
        return sprintService.startSprint(sprintId, request);
    }

    @PostMapping("/sprints/{sprintId}/complete")
    public CompleteSprintResponse completeSprint(
            @PathVariable("sprintId") UUID sprintId,
            @Valid @RequestBody CompleteSprintRequest request) {
        mutationGuard.authorizeMutation();
        return sprintService.completeSprint(sprintId, request);
    }
}
