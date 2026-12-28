package io.devflow.auth.api;

import io.devflow.auth.api.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for {@code POST /api/v1/auth/change-password}.
 *
 * <p>Password complexity rules match registration and password reset (8..72 characters,
 * at most 72 UTF-8 bytes for BCrypt, lowercase + uppercase + digit).
 */
public record ChangePasswordRequest(
        @NotBlank(message = "Current password is required")
        @Size(max = 72, message = "Current password is malformed")
        String currentPassword,

        // BCrypt only uses the first 72 bytes of input, hence the upper bound.
        @NotBlank(message = "New password is required")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        @MaxUtf8Bytes(value = MaxUtf8Bytes.BCRYPT_MAX, message = "Password must not exceed 72 bytes (accented characters count as 2 or more)")
        @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).*$",
                message = "Password must contain at least one lowercase letter, one uppercase letter and one digit")
        String newPassword,

        // Language of the page that sent this, for the email. Anything but "en" means Vietnamese.
        @Size(max = 16, message = "Language is too long")
        String language
) {

    public ChangePasswordRequest(String currentPassword, String newPassword) {
        this(currentPassword, newPassword, null);
    }

    @Override
    public String toString() {
        return "ChangePasswordRequest[currentPassword=***, newPassword=***]";
    }
}
