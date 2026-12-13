package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Collection of shared board presets and the caller's personal presets for a single board. */
public record BoardFilterPresetListResponse(
        UUID boardId,
        List<BoardFilterPresetResponse> presets) {

    public BoardFilterPresetListResponse {
        presets = presets == null ? List.of() : List.copyOf(presets);
    }
}
