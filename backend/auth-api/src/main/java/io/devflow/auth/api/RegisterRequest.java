package io.devflow.auth.api;

import io.devflow.auth.api.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request payload for registering a new user account.
 * The account stays {@code PENDING_VERIFICATION} until the emailed link is confirmed.
 */
public record RegisterRequest(
        @NotBlank(message = "Email is required")
        @Email(message = "Invalid email format")
        @Size(max = 254, message = "Email must not exceed 254 characters")
        String email,

        // BCrypt only uses the first 72 bytes of input, hence the upper bound.
        @NotBlank(message = "Password is required")
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        @MaxUtf8Bytes(value = MaxUtf8Bytes.BCRYPT_MAX, message = "Password must not exceed 72 bytes (accented characters count as 2 or more)")
        @Pattern(regexp = "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d).*$",
                message = "Password must contain at least one lowercase letter, one uppercase letter and one digit")
        String password,

        // Optional display name; when omitted or blank, the server derives a default from the email local-part.
        @Size(max = 255, message = "Full name must not exceed 255 characters")
        String fullName,

        // Cloudflare Turnstile response token from the registration form; required when bot protection is on.
        @Size(max = 2048, message = "Security check token is too long")
        String turnstileToken,

        // Language of the page that sent this, for the email. Anything but "en" means Vietnamese.
        @Size(max = 16, message = "Language is too long")
        String language
) {

    public RegisterRequest(String email, String password) {
        this(email, password, null, null);
    }

    public RegisterRequest(String email, String password, String fullName) {
        this(email, password, fullName, null);
    }

    public RegisterRequest(String email, String password, String fullName, String turnstileToken) {
        this(email, password, fullName, turnstileToken, null);
    }

    @Override
    public String toString() {
        return "RegisterRequest[email=" + email + ", fullName=" + fullName + "]";
    }
}
