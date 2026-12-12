package io.devflow.board.internal;

import io.devflow.board.api.CreateLabelRequest;
import io.devflow.board.api.LabelResponse;
import io.devflow.board.internal.dto.PatchLabelRequest;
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

/** Authenticated board label catalog and task label assignment endpoints (T-053). */
@RestController
@RequestMapping("/api/v1")
public class BoardLabelController {

    private final BoardLabelService labelService;

    public BoardLabelController(BoardLabelService labelService) {
        this.labelService = labelService;
    }

    @GetMapping("/boards/{boardId}/labels")
    public List<LabelResponse> listLabels(@PathVariable("boardId") UUID boardId) {
        return labelService.listLabels(boardId);
    }

    @PostMapping("/boards/{boardId}/labels")
    public ResponseEntity<LabelResponse> createLabel(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateLabelRequest request) {
        LabelResponse label = labelService.createLabel(boardId, request);
        return ResponseEntity.created(URI.create("/api/v1/boards/" + boardId + "/labels/" + label.id()))
                .body(label);
    }

    @PatchMapping("/boards/{boardId}/labels/{labelId}")
    public LabelResponse updateLabel(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("labelId") UUID labelId,
            @RequestBody PatchLabelRequest request) {
        return labelService.updateLabel(boardId, labelId, request);
    }

    @DeleteMapping("/boards/{boardId}/labels/{labelId}")
    public ResponseEntity<Void> deleteLabel(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("labelId") UUID labelId) {
        labelService.deleteLabel(boardId, labelId);
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/tasks/{taskId}/labels/{labelId}")
    public ResponseEntity<Void> attachLabel(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("labelId") UUID labelId) {
        labelService.attachLabel(taskId, labelId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/tasks/{taskId}/labels/{labelId}")
    public ResponseEntity<Void> detachLabel(
            @PathVariable("taskId") UUID taskId,
            @PathVariable("labelId") UUID labelId) {
        labelService.detachLabel(taskId, labelId);
        return ResponseEntity.noContent().build();
    }
}