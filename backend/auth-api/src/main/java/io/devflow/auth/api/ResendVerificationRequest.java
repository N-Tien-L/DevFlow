package io.devflow.auth.api;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Request payload for re-sending the verification email.
 */
public record ResendVerificationRequest(
        @NotBlank(message = "Email is required")
        @Email(message = "Invalid email format")
        @Size(max = 254, message = "Email must not exceed 254 characters")
        String email,

        // Language of the page that sent this, for the email. Anything but "en" means Vietnamese.
        @Size(max = 16, message = "Language is too long")
        String language
) {

    public ResendVerificationRequest(String email) {
        this(email, null);
    }
}
