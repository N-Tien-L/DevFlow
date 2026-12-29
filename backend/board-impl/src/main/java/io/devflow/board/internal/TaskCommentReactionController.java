package io.devflow.board.internal;

import io.devflow.board.api.AddCommentReactionRequest;
import io.devflow.board.api.CommentReactionsResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated endpoints to add and remove allowlisted emoji reactions on task comments (T-077). */
@RestController
@RequestMapping("/api/v1")
public class TaskCommentReactionController {

    private final TaskCommentReactionService reactionService;
    private final TaskMutationRequestGuard mutationGuard;

    public TaskCommentReactionController(
            TaskCommentReactionService reactionService,
            TaskMutationRequestGuard mutationGuard) {
        this.reactionService = reactionService;
        this.mutationGuard = mutationGuard;
    }

    @PostMapping("/tasks/{taskId}/comments/{commentId}/reactions")
    public ResponseEntity<CommentReactionsResponse> addReaction(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("commentId") UUID commentId,
            @Valid @RequestBody AddCommentReactionRequest request) {
        mutationGuard.authorizeMutation();
        TaskCommentReactionService.MutationResult result = reactionService.addReaction(taskId, commentId, request);
        CacheControl noStore = CacheControl.noStore().cachePrivate();
        if (result.created()) {
            URI location = URI.create("/api/v1/tasks/" + taskId + "/comments/" + commentId
                    + "/reactions/" + request.emoji().name());
            return ResponseEntity.created(location).cacheControl(noStore).body(result.response());
        }
        return ResponseEntity.ok().cacheControl(noStore).body(result.response());
    }

    @DeleteMapping("/tasks/{taskId}/comments/{commentId}/reactions/{emoji}")
    public ResponseEntity<CommentReactionsResponse> removeReaction(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("commentId") UUID commentId,
            @PathVariable("emoji") String emoji) {
        mutationGuard.authorizeMutation();
        CommentReactionsResponse response = reactionService.removeReaction(taskId, commentId, emoji);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(response);
    }
}
