package io.devflow.auth.api;

import jakarta.validation.constraints.Size;

/**
 * Request body for {@code PATCH /api/v1/auth/me}.
 *
 * <p>Null fields are left unchanged. Setting {@code avatarUrl} to {@code ""} clears the avatar to {@code null}.
 * Rejects requests where both {@code fullName} and {@code avatarUrl} are {@code null}.
 */
public record UpdateProfileRequest(
        @Size(max = 255, message = "Full name must not exceed 255 characters")
        String fullName,

        @Size(max = 512, message = "Avatar URL must not exceed 512 characters")
        String avatarUrl
) {
}
