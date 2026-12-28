package io.devflow.split.auth;

import io.devflow.split.contract.auth.AuthDecisionRequest;
import io.devflow.split.contract.auth.AuthDecisionResponse;
import io.devflow.split.contract.auth.AuthDecisionStatus;
import jakarta.servlet.http.HttpServletRequest;
import java.security.cert.X509Certificate;
import java.time.Clock;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

/** Register on the private Auth listener behind the Gate A caller assertion verifier. */
@RestController
public final class InternalAuthDecisionController {
    public static final String PATH = "/internal/auth/decisions";

    /**
     * Set only by the private ingress after authenticating the TLS peer and verifying the assertion's signature,
     * audience, expiry and bindings to the peer, operation, credential, request and target workspace.
     */
    public static final String VERIFIED_REQUEST_ATTRIBUTE = "io.devflow.split.auth.verifiedDecisionRequest";

    private final LiveInternalAuthDecisionService decisions;
    private final Clock clock;

    public InternalAuthDecisionController(LiveInternalAuthDecisionService decisions, Clock clock) {
        this.decisions = decisions;
        this.clock = clock;
    }

    @PostMapping(PATH)
    public ResponseEntity<AuthDecisionResponse> decide(
            @RequestAttribute(name = VERIFIED_REQUEST_ATTRIBUTE, required = false) AuthDecisionRequest verifiedRequest,
            HttpServletRequest request) {
        AuthDecisionRequest sanitized = verifiedRequest == null ? null : new AuthDecisionRequest(
                verifiedRequest.callerService(), verifiedRequest.operation(), verifiedRequest.transport(),
                verifiedRequest.credentialKind(), verifiedRequest.presentedCredential(),
                verifiedRequest.targetWorkspaceId(), verifiedRequest.correlationId(),
                verifiedRequest.assertionId(), verifiedRequest.requestTime(), verifiedRequest.deadline(), false);
        AuthDecisionResponse decision = sanitized != null && hasTlsPeer(request)
                ? decisions.evaluate(sanitized)
                : AuthDecisionResponse.deny(AuthDecisionStatus.DENY_UNAUTHORIZED_CALLER, 401,
                        AuthDecisionResponse.CODE_UNAUTHORIZED, clock.instant());
        return ResponseEntity.status(decision.httpStatus()).cacheControl(CacheControl.noStore()).body(decision);
    }

    private static boolean hasTlsPeer(HttpServletRequest request) {
        return request.isSecure()
                && request.getAttribute("jakarta.servlet.request.X509Certificate") instanceof X509Certificate[] chain
                && chain.length > 0;
    }
}
