package io.devflow.board.internal;

import io.devflow.board.api.CreateTaskLinkRequest;
import io.devflow.board.api.TaskLinkResponse;
import io.devflow.board.api.TaskLinksResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated same-board task dependency link endpoints (T-066). */
@RestController
@RequestMapping("/api/v1/tasks/{taskId}/links")
public class TaskLinkController {

    private final TaskLinkService linkService;
    private final TaskMutationRequestGuard mutationGuard;

    public TaskLinkController(TaskLinkService linkService, TaskMutationRequestGuard mutationGuard) {
        this.linkService = linkService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping
    public TaskLinksResponse listLinks(@PathVariable("taskId") UUID taskId) {
        return linkService.listLinks(taskId);
    }

    @PostMapping
    public ResponseEntity<TaskLinkResponse> createLink(
            @PathVariable("taskId") UUID taskId,
            @Valid @RequestBody CreateTaskLinkRequest request) {
        mutationGuard.authorizeMutation();
        TaskLinkResponse created = linkService.createLink(taskId, request);
        return ResponseEntity.created(URI.create("/api/v1/tasks/" + taskId + "/links/" + created.id()))
                .body(created);
    }

    @DeleteMapping("/{linkId}")
    public ResponseEntity<Void> deleteLink(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("linkId") UUID linkId) {
        mutationGuard.authorizeMutation();
        linkService.deleteLink(taskId, linkId);
        return ResponseEntity.noContent().build();
    }
}
