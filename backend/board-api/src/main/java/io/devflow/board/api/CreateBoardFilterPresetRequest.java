package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/** Request payload to create a personal ({@code USER}) or shared ({@code BOARD}) filter preset. */
public record CreateBoardFilterPresetRequest(
        @NotBlank(message = "Preset name is required.") String name,
        @NotNull(message = "Preset scope is required.") FilterPresetScope scope,
        @NotNull(message = "Filter criteria are required.") BoardFilterCriteria criteria) {}
