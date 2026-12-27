package io.devflow.auth.internal;

import io.devflow.auth.api.DeleteAccountRequest;
import io.devflow.auth.api.ForgotPasswordRequest;
import io.devflow.auth.api.MessageResponse;
import io.devflow.auth.api.RegisterRequest;
import io.devflow.auth.api.RegisterResponse;
import io.devflow.auth.api.ResendVerificationRequest;
import io.devflow.auth.api.ResetPasswordRequest;
import io.devflow.auth.api.VerifyEmailRequest;
import io.devflow.auth.internal.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Registration, password reset and account deletion endpoints for the monolith. */
@RestController
@RequestMapping("/api/v1/auth")
class AccountLifecycleController {

    private final RegistrationService registrationService;
    private final PasswordResetService passwordResetService;
    private final AccountDeletionService accountDeletionService;

    AccountLifecycleController(RegistrationService registrationService, PasswordResetService passwordResetService,
                               AccountDeletionService accountDeletionService) {
        this.registrationService = registrationService;
        this.passwordResetService = passwordResetService;
        this.accountDeletionService = accountDeletionService;
    }

    /**
     * Registers a new account in {@code PENDING_VERIFICATION} state and emails a verification link.
     * No tokens are issued until the email is verified. Requires a Turnstile token when bot protection is on.
     */
    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(
            @Valid @RequestBody RegisterRequest request, HttpServletRequest servletRequest) {
        RegisterResponse response = registrationService.register(request, servletRequest.getRemoteAddr());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Confirms the token from the verification email and activates the account.
     */
    @PostMapping("/verify-email")
    public ResponseEntity<MessageResponse> verifyEmail(@Valid @RequestBody VerifyEmailRequest request) {
        return ResponseEntity.ok(registrationService.verifyEmail(request));
    }

    /**
     * Re-sends the verification email. Always answers 202 to avoid disclosing which emails are registered.
     */
    @PostMapping("/resend-verification")
    public ResponseEntity<MessageResponse> resendVerification(
            @Valid @RequestBody ResendVerificationRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(registrationService.resendVerification(request));
    }

    /**
     * Starts a password reset. Always answers 202 with the same message, whether or not the email has an account.
     * Requires a Turnstile token when bot protection is on.
     */
    @PostMapping("/forgot-password")
    public ResponseEntity<MessageResponse> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest request, HttpServletRequest servletRequest) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(passwordResetService.forgotPassword(request, servletRequest.getRemoteAddr()));
    }

    /**
     * Sets a new password with the token from the reset email and signs the user out everywhere.
     */
    @PostMapping("/reset-password")
    public ResponseEntity<MessageResponse> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        return ResponseEntity.ok(passwordResetService.resetPassword(request));
    }

    /**
     * Permanently deletes the caller's account after re-checking the password (T-009). Answers 204; 403 for a
     * wrong password, 409 while the caller still owns workspaces with other members.
     */
    @DeleteMapping("/me")
    public ResponseEntity<Void> deleteAccount(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody DeleteAccountRequest request,
            HttpServletRequest servletRequest) {
        accountDeletionService.deleteAccount(principal.getId(), request, servletRequest.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }
}
