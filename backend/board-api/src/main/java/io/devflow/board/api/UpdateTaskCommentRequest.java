package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Replacement text from the authenticated author. The service applies the sanitized code point limit. */
public record UpdateTaskCommentRequest(@NotBlank @Size(max = 32_768) String content) {}
