package io.devflow.board.internal;

import io.devflow.board.api.BoardBulkActionRequest;
import io.devflow.board.api.BoardBulkActionResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated endpoint for bounded multi-select bulk task mutations on a board (T-068). */
@RestController
@RequestMapping("/api/v1")
public class BoardBulkActionController {

    private final BoardBulkActionService bulkActionService;
    private final TaskMutationRequestGuard mutationGuard;

    public BoardBulkActionController(
            BoardBulkActionService bulkActionService,
            TaskMutationRequestGuard mutationGuard) {
        this.bulkActionService = bulkActionService;
        this.mutationGuard = mutationGuard;
    }

    @PostMapping("/boards/{boardId}/bulk-actions")
    public BoardBulkActionResponse executeBulkAction(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody BoardBulkActionRequest request) {
        mutationGuard.authorizeMutation();
        return bulkActionService.execute(boardId, request);
    }
}
