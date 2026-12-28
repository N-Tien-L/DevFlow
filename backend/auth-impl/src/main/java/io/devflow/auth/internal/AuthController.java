package io.devflow.auth.internal;

import io.devflow.auth.api.AuthResponse;
import io.devflow.auth.api.ChangePasswordRequest;
import io.devflow.auth.api.LoginRequest;
import io.devflow.auth.api.LogoutRequest;
import io.devflow.auth.api.MfaRequiredResponse;
import io.devflow.auth.api.RefreshTokenRequest;
import io.devflow.auth.api.SignInResponse;
import io.devflow.auth.api.UpdateProfileRequest;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceMemberPageResponse;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.auth.internal.antiabuse.TurnstileService;
import io.devflow.auth.internal.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API controller for authentication, token refresh,
 * user profile retrieval, and workspace membership queries.
 * Workspace creation and invitations live in {@link WorkspaceController}.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final PasswordChangeService passwordChangeService;
    private final TurnstileService turnstile;

    public AuthController(AuthService authService, TurnstileService turnstile,
                          PasswordChangeService passwordChangeService) {
        this.authService = authService;
        this.turnstile = turnstile;
        this.passwordChangeService = passwordChangeService;
    }

    /**
     * Authenticates credentials and issues JWT access and refresh tokens.
     * Rate limited by {@link io.devflow.auth.internal.security.RateLimitingInterceptor}.
     */
    @PostMapping("/login")
    public ResponseEntity<SignInResponse> login(@Valid @RequestBody LoginRequest request,
            @RequestHeader(name = HttpHeaders.USER_AGENT, required = false) String userAgent,
            HttpServletRequest servletRequest) {
        turnstile.verify(request.turnstileToken(), servletRequest.getRemoteAddr());
        SignInResponse result = authService.login(request, userAgent);
        return signInResponse(result).body(result);
    }

    static ResponseEntity.BodyBuilder signInResponse(SignInResponse response) {
        HttpStatus status = response instanceof MfaRequiredResponse ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore());
    }

    /**
     * Issues a new access token using a valid refresh token.
     */
    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        AuthResponse response = authService.refreshToken(request);
        return ResponseEntity.ok(response);
    }

    /**
     * Retrieves the profile summary of the currently authenticated user.
     */
    @GetMapping("/me")
    public ResponseEntity<UserSummary> getCurrentUser(@AuthenticationPrincipal UserPrincipal principal) {
        UserSummary summary = authService.getCurrentUser(principal.getId());
        return ResponseEntity.ok(summary);
    }

    /**
     * Retrieves the list of workspaces that the current user belongs to.
     */
    @GetMapping("/workspaces")
    public ResponseEntity<List<WorkspaceSummary>> getUserWorkspaces(@AuthenticationPrincipal UserPrincipal principal) {
        List<WorkspaceSummary> workspaces = authService.getUserWorkspaces(principal.getId());
        return ResponseEntity.ok(workspaces);
    }

    @GetMapping("/workspaces/{workspaceId}/members")
    public ResponseEntity<WorkspaceMemberPageResponse> getWorkspaceMembers(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "q", defaultValue = "") String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok(authService.getWorkspaceMembers(principal.getId(), workspaceId, q, page, size));
    }

    /**
     * Idempotent sign-out: revokes the supplied refresh-token family and session metadata when validly signed and found.
     * Public so clients with an expired access token can still log out.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody(required = false) LogoutRequest request) {
        authService.logout(request);
        return ResponseEntity.noContent().build();
    }
    /**
     * Updates the authenticated user's display name and/or HTTPS avatar URL.
     */
    @PatchMapping("/me")
    public ResponseEntity<UserSummary> updateProfile(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody UpdateProfileRequest request) {
        return ResponseEntity.ok(authService.updateProfile(principal.getId(), request));
    }

    /**
     * Changes the authenticated user's password, revokes all prior sessions/PATs/handoffs, and returns fresh tokens.
     */
    @PostMapping("/change-password")
    public ResponseEntity<AuthResponse> changePassword(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody ChangePasswordRequest request,
            HttpServletRequest servletRequest) {
        AuthResponse response = passwordChangeService.changePassword(
                principal, request, servletRequest.getHeader(HttpHeaders.USER_AGENT));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }
}
