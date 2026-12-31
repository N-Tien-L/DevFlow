package io.devflow.board.internal;

import io.devflow.board.api.PlannedTasksRequest;
import io.devflow.board.api.PlannedTasksResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Creates the tasks of a reviewed plan together. */
@RestController
@RequestMapping("/api/v1")
public class PlannedTasksController {

    private final PlannedTasksService plannedTasksService;
    private final TaskMutationRequestGuard mutationGuard;

    public PlannedTasksController(PlannedTasksService plannedTasksService, TaskMutationRequestGuard mutationGuard) {
        this.plannedTasksService = plannedTasksService;
        this.mutationGuard = mutationGuard;
    }

    @PostMapping("/boards/{boardId}/planned-tasks")
    public ResponseEntity<PlannedTasksResponse> create(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody PlannedTasksRequest request) {
        // One plan holds at most six tasks and counts as one write, like a bulk action.
        mutationGuard.authorizeMutation();
        PlannedTasksResponse response = plannedTasksService.create(boardId, request);
        return ResponseEntity.status(response.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(response);
    }
}
