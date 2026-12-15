package io.devflow.gitci.api;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record CiFailureClusterRequest(
        @NotNull UUID workspaceId, @NotNull UUID repositoryId, @NotNull UUID failureId) {
}
