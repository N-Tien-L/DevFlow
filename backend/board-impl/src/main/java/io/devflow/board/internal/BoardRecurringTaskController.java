package io.devflow.board.internal;

import io.devflow.board.api.CreateRecurringTaskRequest;
import io.devflow.board.api.RecurringTaskResponse;
import io.devflow.board.internal.dto.PatchRecurringTaskRequest;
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

/** Authenticated REST endpoints for board recurring task schedules (T-075). */
@RestController
@RequestMapping("/api/v1")
public class BoardRecurringTaskController {

    private final BoardRecurringTaskService recurringTaskService;
    private final TaskMutationRequestGuard mutationGuard;

    public BoardRecurringTaskController(
            BoardRecurringTaskService recurringTaskService,
            TaskMutationRequestGuard mutationGuard) {
        this.recurringTaskService = recurringTaskService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/boards/{boardId}/recurring-tasks")
    public List<RecurringTaskResponse> listSchedules(@PathVariable("boardId") UUID boardId) {
        return recurringTaskService.listSchedules(boardId);
    }

    @PostMapping("/boards/{boardId}/recurring-tasks")
    public ResponseEntity<RecurringTaskResponse> createSchedule(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateRecurringTaskRequest request) {
        mutationGuard.authorizeMutation();
        RecurringTaskResponse created = recurringTaskService.createSchedule(boardId, request);
        return ResponseEntity.created(
                URI.create("/api/v1/boards/" + boardId + "/recurring-tasks/" + created.id())).body(created);
    }

    @PatchMapping("/boards/{boardId}/recurring-tasks/{recurringTaskId}")
    public RecurringTaskResponse updateSchedule(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("recurringTaskId") UUID recurringTaskId,
            @RequestBody PatchRecurringTaskRequest request) {
        mutationGuard.authorizeMutation();
        return recurringTaskService.updateSchedule(boardId, recurringTaskId, request);
    }

    @DeleteMapping("/boards/{boardId}/recurring-tasks/{recurringTaskId}")
    public ResponseEntity<Void> deleteSchedule(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("recurringTaskId") UUID recurringTaskId) {
        mutationGuard.authorizeMutation();
        recurringTaskService.deleteSchedule(boardId, recurringTaskId);
        return ResponseEntity.noContent().build();
    }
}
