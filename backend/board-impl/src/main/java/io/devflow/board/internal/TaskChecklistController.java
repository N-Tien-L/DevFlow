package io.devflow.board.internal;

import io.devflow.board.api.CreateChecklistItemRequest;
import io.devflow.board.api.TaskChecklistItemResponse;
import io.devflow.board.internal.dto.PatchChecklistItemRequest;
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

/** Authenticated task checklist item endpoints (T-065). */
@RestController
@RequestMapping("/api/v1")
public class TaskChecklistController {

    private final TaskChecklistService checklistService;
    private final TaskMutationRequestGuard mutationGuard;

    public TaskChecklistController(
            TaskChecklistService checklistService,
            TaskMutationRequestGuard mutationGuard) {
        this.checklistService = checklistService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/tasks/{taskId}/checklist-items")
    public List<TaskChecklistItemResponse> listItems(@PathVariable("taskId") UUID taskId) {
        return checklistService.listItems(taskId);
    }

    @PostMapping("/tasks/{taskId}/checklist-items")
    public ResponseEntity<TaskChecklistItemResponse> createItem(
            @PathVariable("taskId") UUID taskId,
            @Valid @RequestBody CreateChecklistItemRequest request) {
        mutationGuard.authorizeMutation();
        TaskChecklistItemResponse created = checklistService.createItem(taskId, request);
        return ResponseEntity.created(
                URI.create("/api/v1/tasks/" + taskId + "/checklist-items/" + created.id())).body(created);
    }

    @PatchMapping("/tasks/{taskId}/checklist-items/{itemId}")
    public TaskChecklistItemResponse updateItem(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("itemId") UUID itemId,
            @RequestBody PatchChecklistItemRequest request) {
        mutationGuard.authorizeMutation();
        return checklistService.updateItem(taskId, itemId, request);
    }

    @DeleteMapping("/tasks/{taskId}/checklist-items/{itemId}")
    public ResponseEntity<Void> deleteItem(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("itemId") UUID itemId) {
        mutationGuard.authorizeMutation();
        checklistService.deleteItem(taskId, itemId);
        return ResponseEntity.noContent().build();
    }
}
