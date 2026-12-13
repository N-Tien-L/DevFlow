package io.devflow.board.internal;

import io.devflow.board.api.BacklogResponse;
import io.devflow.board.api.ReorderBacklogTaskRequest;
import io.devflow.board.api.ReorderBacklogTaskResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated product backlog listing and LexoRank reordering endpoints. */
@RestController
@RequestMapping("/api/v1")
public class BacklogController {

    private final BacklogService backlogService;
    private final TaskMutationRequestGuard mutationGuard;

    public BacklogController(BacklogService backlogService, TaskMutationRequestGuard mutationGuard) {
        this.backlogService = backlogService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/boards/{boardId}/backlog")
    public BacklogResponse getBacklog(@PathVariable("boardId") UUID boardId) {
        return backlogService.getBacklog(boardId);
    }

    @PatchMapping("/boards/{boardId}/backlog/rank")
    public ReorderBacklogTaskResponse reorderBacklogTask(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody ReorderBacklogTaskRequest request) {
        mutationGuard.authorizeMutation();
        return backlogService.reorderTask(boardId, request);
    }
}
