package io.devflow.auth.internal.mfa;

import io.devflow.auth.api.AuthResponse;
import io.devflow.auth.api.MfaVerifyRequest;
import io.devflow.auth.internal.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class MfaChallengeController {

    private final AuthService auth;

    MfaChallengeController(AuthService auth) {
        this.auth = auth;
    }

    @PostMapping("/api/v1/auth/mfa/challenge/verify")
    ResponseEntity<AuthResponse> verify(@Valid @RequestBody MfaVerifyRequest request,
            @RequestHeader(name = HttpHeaders.USER_AGENT, required = false) String userAgent) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(auth.verifyMfa(request, userAgent));
    }
}
