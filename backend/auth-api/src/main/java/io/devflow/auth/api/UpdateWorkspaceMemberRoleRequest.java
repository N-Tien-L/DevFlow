package io.devflow.auth.api;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotBlank;

/** Requested role for an existing workspace member. Owner is reserved for ownership transfer. */
public record UpdateWorkspaceMemberRoleRequest(
        @NotBlank(message = "Role is required")
        @Pattern(regexp = "(?i)^(ADMIN|MEMBER)$", message = "Role must be ADMIN or MEMBER")
        String role
) {}
