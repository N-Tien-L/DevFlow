package io.devflow.board.internal;

import io.devflow.board.api.BoardFilterPresetListResponse;
import io.devflow.board.api.BoardFilterPresetResponse;
import io.devflow.board.api.CreateBoardFilterPresetRequest;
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

/** Authenticated endpoints for personal ({@code USER}) and shared ({@code BOARD}) saved filter presets (T-068). */
@RestController
@RequestMapping("/api/v1")
public class BoardFilterPresetController {

    private final BoardFilterPresetService presetService;
    private final TaskMutationRequestGuard mutationGuard;

    public BoardFilterPresetController(
            BoardFilterPresetService presetService,
            TaskMutationRequestGuard mutationGuard) {
        this.presetService = presetService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping({"/boards/{boardId}/filter-presets", "/boards/{boardId}/filters"})
    public BoardFilterPresetListResponse listPresets(@PathVariable("boardId") UUID boardId) {
        return presetService.listPresets(boardId);
    }

    @PostMapping("/boards/{boardId}/filter-presets")
    public ResponseEntity<BoardFilterPresetResponse> createPreset(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateBoardFilterPresetRequest request) {
        mutationGuard.authorizeMutation();
        BoardFilterPresetResponse created = presetService.createPreset(boardId, request);
        return ResponseEntity.created(
                URI.create("/api/v1/boards/" + boardId + "/filter-presets/" + created.id())).body(created);
    }

    @DeleteMapping("/boards/{boardId}/filter-presets/{presetId}")
    public ResponseEntity<Void> deletePreset(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("presetId") UUID presetId) {
        mutationGuard.authorizeMutation();
        presetService.deletePreset(boardId, presetId);
        return ResponseEntity.noContent().build();
    }
}
