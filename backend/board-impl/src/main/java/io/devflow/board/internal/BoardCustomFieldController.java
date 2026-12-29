package io.devflow.board.internal;

import io.devflow.board.api.BoardCustomFieldResponse;
import io.devflow.board.api.CreateBoardCustomFieldRequest;
import io.devflow.board.api.TaskCustomFieldsResponse;
import io.devflow.board.api.UpdateTaskCustomFieldValuesRequest;
import io.devflow.board.internal.dto.PatchBoardCustomFieldRequest;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated endpoints for board custom field definitions and task custom field values (T-076). */
@RestController
@RequestMapping("/api/v1")
public class BoardCustomFieldController {

    private final BoardCustomFieldService customFieldService;
    private final TaskMutationRequestGuard mutationGuard;

    public BoardCustomFieldController(
            BoardCustomFieldService customFieldService,
            TaskMutationRequestGuard mutationGuard) {
        this.customFieldService = customFieldService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/boards/{boardId}/custom-fields")
    public List<BoardCustomFieldResponse> listFields(@PathVariable("boardId") UUID boardId) {
        return customFieldService.listFields(boardId);
    }

    @PostMapping("/boards/{boardId}/custom-fields")
    public ResponseEntity<BoardCustomFieldResponse> createField(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateBoardCustomFieldRequest request) {
        mutationGuard.authorizeMutation();
        BoardCustomFieldResponse created = customFieldService.createField(boardId, request);
        return ResponseEntity.created(
                URI.create("/api/v1/boards/" + boardId + "/custom-fields/" + created.id())).body(created);
    }

    @PatchMapping("/boards/{boardId}/custom-fields/{fieldId}")
    public BoardCustomFieldResponse updateField(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("fieldId") UUID fieldId,
            @RequestBody PatchBoardCustomFieldRequest request) {
        mutationGuard.authorizeMutation();
        return customFieldService.updateField(boardId, fieldId, request);
    }

    @DeleteMapping("/boards/{boardId}/custom-fields/{fieldId}")
    public ResponseEntity<Void> deleteField(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("fieldId") UUID fieldId) {
        mutationGuard.authorizeMutation();
        customFieldService.deleteField(boardId, fieldId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/tasks/{taskId}/custom-fields")
    public TaskCustomFieldsResponse getTaskValues(@PathVariable("taskId") UUID taskId) {
        return customFieldService.getTaskValues(taskId);
    }

    @PutMapping("/tasks/{taskId}/custom-fields")
    public TaskCustomFieldsResponse putTaskValues(
            @PathVariable("taskId") UUID taskId,
            @Valid @RequestBody UpdateTaskCustomFieldValuesRequest request) {
        mutationGuard.authorizeMutation();
        return customFieldService.putTaskValues(taskId, request);
    }
}
