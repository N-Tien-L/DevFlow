package io.devflow.auth.internal;

import io.devflow.auth.api.AuthProvidersResponse;
import io.devflow.auth.api.MobileOAuthAuthorizeRequest;
import io.devflow.auth.api.MobileOAuthCompletionResponse;
import io.devflow.auth.api.MobileOAuthExchangeRequest;
import io.devflow.auth.api.MobileOAuthIntent;
import io.devflow.auth.api.OAuthExchangeRequest;
import io.devflow.auth.api.OAuthStartResponse;
import io.devflow.auth.api.SignInMethodsResponse;
import io.devflow.auth.api.SignInResponse;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.mfa.MfaEnrollmentCookie;
import io.devflow.auth.internal.mfa.MfaEnrollmentService;
import io.devflow.auth.internal.oauth.GitHubIdentityService;
import io.devflow.auth.internal.oauth.GitHubOAuthCallbackService;
import io.devflow.auth.internal.oauth.GitHubOAuthProperties;
import io.devflow.auth.internal.oauth.MobileOAuthCompletionService;
import io.devflow.auth.internal.oauth.OAuthFlowService;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * GitHub sign-in, linking and re-authentication (T-049).
 *
 * <ul>
 *   <li>{@code GET /providers}: public; whether GitHub sign-in is enabled.</li>
 *   <li>{@code POST /oauth/github/authorize}: public; starts a LOGIN flow.</li>
 *   <li>{@code POST /oauth/github/link}, {@code /reauth}: authenticated; start LINK or REAUTH flows.</li>
 *   <li>{@code GET /oauth/github/callback}: public browser redirect from GitHub; answers with a redirect.</li>
 *   <li>{@code POST /oauth/exchange}: public; trades the single-use handoff code for DevFlow JWTs.</li>
 *   <li>{@code POST /oauth/mobile/authorize}: LOGIN is public; LINK and REAUTH need an access token (M-022).</li>
 *   <li>{@code POST /oauth/mobile/exchange}: public; PKCE-bound mobile sign-in.</li>
 *   <li>{@code POST /oauth/mobile/complete}: authenticated; confirms a mobile LINK or REAUTH with PKCE.</li>
 *   <li>{@code GET /me/sign-in-methods}, {@code DELETE /identities/github}: authenticated, own account only.</li>
 * </ul>
 * With GitHub sign-in disabled every {@code /oauth/**} endpoint answers 404.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class GitHubOAuthController {

    static final String BINDING_COOKIE = "devflow_oauth_binding";
    static final String COOKIE_PATH = "/api/v1/auth/oauth/github";
    /** Binds the handoff code to the browser that finished the callback (login CSRF / session swap). */
    static final String HANDOFF_COOKIE = "devflow_oauth_handoff";
    static final String HANDOFF_COOKIE_PATH = "/api/v1/auth/oauth/exchange";

    private final GitHubOAuthProperties properties;
    private final MfaEnrollmentService mfa;
    private final MfaEnrollmentCookie mfaCookie;
    private final AuthMetrics metrics;
    private final RateLimiterService rateLimits;
    private final OAuthFlowService flowService;
    private final GitHubOAuthCallbackService callbackService;
    private final GitHubIdentityService identityService;
    private final AuthService authService;
    private final MobileOAuthCompletionService mobileCompletion;

    public GitHubOAuthController(GitHubOAuthProperties properties, OAuthFlowService flowService,
                                 GitHubOAuthCallbackService callbackService, GitHubIdentityService identityService,
                                 AuthService authService, AuthMetrics metrics,
                                 MfaEnrollmentService mfa, MfaEnrollmentCookie mfaCookie, RateLimiterService rateLimits,
                                 MobileOAuthCompletionService mobileCompletion) {
        this.metrics = metrics;
        this.mfa = mfa;
        this.mfaCookie = mfaCookie;
        this.rateLimits = rateLimits;
        this.properties = properties;
        this.flowService = flowService;
        this.callbackService = callbackService;
        this.identityService = identityService;
        this.authService = authService;
        this.mobileCompletion = mobileCompletion;
    }

    @GetMapping("/providers")
    public AuthProvidersResponse providers() {
        return AuthProvidersResponse.of(properties.isEnabled());
    }

    @PostMapping("/oauth/github/authorize")
    public ResponseEntity<OAuthStartResponse> authorize() {
        requireEnabled();
        return started(flowService.start(OAuthIntent.LOGIN, null));
    }

    @PostMapping("/oauth/mobile/authorize")
    public ResponseEntity<OAuthStartResponse> mobileAuthorize(
            @Valid @RequestBody MobileOAuthAuthorizeRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        requireEnabled();
        try {
            OAuthFlowService.StartedFlow flow;
            if (request.intent() == MobileOAuthIntent.LOGIN) {
                flow = flowService.startMobile(request, OAuthIntent.LOGIN, null);
            } else if (principal == null) {
                // The path is public for LOGIN, so the filter chain cannot refuse this one.
                throw new InvalidTokenException("Sign in before linking or confirming a GitHub account.");
            } else {
                flow = identityService.startMobile(principal.getId(), request);
            }
            metrics.oauth("mobile_authorize", "started");
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(new OAuthStartResponse(flow.authorizationUrl()));
        } catch (AuthProblemException ex) {
            if ("OAUTH_PKCE_INVALID".equals(ex.getCode())) {
                metrics.oauth("mobile_authorize", "pkce_invalid");
            }
            throw ex;
        }
    }

    @PostMapping("/oauth/github/link")
    public ResponseEntity<OAuthStartResponse> link(@AuthenticationPrincipal UserPrincipal principal) {
        requireEnabled();
        return started(identityService.startLink(principal.getId()));
    }

    @PostMapping("/oauth/github/reauth")
    public ResponseEntity<OAuthStartResponse> reauth(@AuthenticationPrincipal UserPrincipal principal) {
        requireEnabled();
        return started(identityService.startReauth(principal.getId()));
    }

    @PostMapping("/me/mfa/enrollment/github/authorize")
    public ResponseEntity<OAuthStartResponse> mfaAuthorize(@AuthenticationPrincipal UserPrincipal principal) {
        requireEnabled();
        rateLimits.checkRateLimit(RateLimitProperties.MFA_GITHUB, "user:" + principal.getId());
        return started(mfa.authorizeGitHub(principal));
    }

    @GetMapping("/oauth/github/callback")
    public ResponseEntity<Void> callback(
            @RequestParam(name = "code", required = false) String code,
            @RequestParam(name = "state", required = false) String state,
            @RequestParam(name = "error", required = false) String error,
            @CookieValue(name = BINDING_COOKIE, required = false) String binding) {
        requireEnabled();
        GitHubOAuthCallbackService.CallbackResult result = callbackService.handle(code, state, error, binding);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(result.location()));
        if (!result.mobileFlow()) {
            response.header(HttpHeaders.SET_COOKIE, bindingCookie("", 0).toString());
            if (result.handoffBinding() != null) {
                response.header(HttpHeaders.SET_COOKIE,
                        handoffCookie(result.handoffBinding(), properties.getHandoffTtl().toSeconds()).toString());
            }
        }
        if (result.mfaEnrollmentProof() != null) {
            response.header(HttpHeaders.SET_COOKIE, mfaCookie.issue(result.mfaEnrollmentProof()).toString());
        }
        return response
                .header("Referrer-Policy", "no-referrer")
                .cacheControl(CacheControl.noStore())
                .build();
    }

    @PostMapping("/oauth/exchange")
    public ResponseEntity<SignInResponse> exchange(
            @Valid @RequestBody OAuthExchangeRequest request,
            @CookieValue(name = HANDOFF_COOKIE, required = false) String handoffBinding,
            @RequestHeader(name = HttpHeaders.USER_AGENT, required = false) String userAgent) {
        requireEnabled();
        SignInResponse result = authService.exchangeGitHub(request.code(), handoffBinding, userAgent);
        return AuthController.signInResponse(result)
                .header(HttpHeaders.SET_COOKIE, handoffCookie("", 0).toString())
                .body(result);
    }

    @PostMapping("/oauth/mobile/exchange")
    public ResponseEntity<SignInResponse> mobileExchange(
            @Valid @RequestBody MobileOAuthExchangeRequest request,
            HttpServletRequest servletRequest) {
        requireEnabled();
        if (!OAuthFlowService.isValidPkceVerifier(request.codeVerifier())) {
            metrics.oauth("mobile_exchange", "pkce_invalid");
            throw new AuthProblemException(HttpStatus.BAD_REQUEST, "OAUTH_PKCE_INVALID",
                    "Invalid PKCE code verifier.");
        }
        SignInResponse result = authService.exchangeMobile(request.code(), request.codeVerifier(),
                servletRequest.getHeader(HttpHeaders.USER_AGENT));
        metrics.oauth("mobile_exchange", "exchanged");
        return AuthController.signInResponse(result).body(result);
    }

    @PostMapping("/oauth/mobile/complete")
    public ResponseEntity<MobileOAuthCompletionResponse> mobileComplete(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody MobileOAuthExchangeRequest request) {
        requireEnabled();
        if (!OAuthFlowService.isValidPkceVerifier(request.codeVerifier())) {
            metrics.oauth("mobile_complete", "pkce_invalid");
            throw new AuthProblemException(HttpStatus.BAD_REQUEST, "OAUTH_PKCE_INVALID",
                    "Invalid PKCE code verifier.");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(mobileCompletion.complete(principal.getId(), request.code(), request.codeVerifier()));
    }

    @GetMapping("/me/sign-in-methods")
    public SignInMethodsResponse signInMethods(@AuthenticationPrincipal UserPrincipal principal) {
        return identityService.signInMethods(principal.getId());
    }

    @DeleteMapping("/identities/github")
    public ResponseEntity<Void> unlink(@AuthenticationPrincipal UserPrincipal principal) {
        identityService.unlink(principal.getId());
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<OAuthStartResponse> started(OAuthFlowService.StartedFlow flow) {
        long maxAge = properties.getFlowTtl().toSeconds();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, bindingCookie(flow.bindingNonce(), maxAge).toString())
                .cacheControl(CacheControl.noStore())
                .body(new OAuthStartResponse(flow.authorizationUrl()));
    }

    private ResponseCookie bindingCookie(String value, long maxAgeSeconds) {
        // Lax: sent on GitHub's top-level redirect back to the callback, never on cross-site subrequests.
        return ResponseCookie.from(BINDING_COOKIE, value)
                .httpOnly(true)
                .secure(properties.isSecureCookie())
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(maxAgeSeconds)
                .build();
    }

    private ResponseCookie handoffCookie(String value, long maxAgeSeconds) {
        // Strict: the exchange is a same-origin fetch from the SPA; no other site may ever trigger it.
        return ResponseCookie.from(HANDOFF_COOKIE, value)
                .httpOnly(true)
                .secure(properties.isSecureCookie())
                .sameSite("Strict")
                .path(HANDOFF_COOKIE_PATH)
                .maxAge(maxAgeSeconds)
                .build();
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new AuthProblemException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found.");
        }
    }
}
