package io.devflow.ai.api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record CiAnalysisSettingsRequest(
        @NotNull Boolean enabled,
        @NotNull @Min(1) @Max(500) Integer dailyLimit,
        @NotNull @Pattern(regexp = "vi|en", message = "language must be vi or en") String language) {}
