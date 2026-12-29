package io.devflow.gitci.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * Registers a self-serve GitHub repository for a workspace board. The repository field is
 * the canonical {@code owner/name}; the numeric GitHub repository id is learned from the
 * first correctly signed ping.
 */
public record RegisterGitHubRepositoryRequest(
        @NotBlank(message = "repository is required.")
        @Size(max = 140, message = "repository must be at most 140 characters.")
        @Pattern(
                regexp = "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?/[A-Za-z0-9._-]{1,100}$",
                message = "repository must be a GitHub owner/name.")
        String repository,

        @NotNull(message = "boardId is required.")
        UUID boardId) {
}