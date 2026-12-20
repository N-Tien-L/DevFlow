package io.devflow.auth.internal.mfa;

import io.devflow.auth.api.validation.MaxUtf8Bytes;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.verification.VerificationProperties;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/me/mfa")
class MfaController {

    private static final String TOTP = "[0-9]{6}";
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";

    private final MfaEnrollmentService enrollment;
    private final MfaEnrollmentCookie cookies;
    private final RateLimiterService rateLimits;
    private final String frontendOrigin;

    MfaController(MfaEnrollmentService enrollment, MfaEnrollmentCookie cookies, RateLimiterService rateLimits,
                  VerificationProperties verification) {
        this.enrollment = enrollment;
        this.cookies = cookies;
        this.rateLimits = rateLimits;
        URI frontend = URI.create(verification.getFrontendBaseUrl());
        this.frontendOrigin = frontend.getScheme() + "://" + frontend.getRawAuthority();
    }

    @GetMapping
    ResponseEntity<MfaFactors.Settings> settings(@AuthenticationPrincipal UserPrincipal caller) {
        throttle(RateLimitProperties.MFA_SETTINGS, caller);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(enrollment.settings(caller.getId()));
    }

    @PostMapping("/enrollment")
    ResponseEntity<MfaEnrollmentService.Provisioning> start(
            @AuthenticationPrincipal UserPrincipal caller,
            @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin,
            @CookieValue(name = MfaEnrollmentCookie.NAME, required = false) String proof,
            @RequestBody @Valid StartRequest request) {
        throttle(RateLimitProperties.MFA_ENROLLMENT, caller);
        String sameOriginProof = frontendOrigin.equals(origin) ? proof : null;
        MfaEnrollmentService.Provisioning result = enrollment.start(caller, request.password(), sameOriginProof);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString()).body(result);
    }

    @PostMapping("/enrollment/confirm")
    ResponseEntity<MfaEnrollmentService.RecoveryBatch> confirm(
            @AuthenticationPrincipal UserPrincipal caller, @RequestBody @Valid ConfirmRequest request) {
        throttle(RateLimitProperties.MFA_CONFIRM, caller);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(enrollment.confirm(caller, UUID.fromString(request.enrollmentId()), request.code()));
    }

    @PostMapping("/recovery-codes/replace")
    ResponseEntity<MfaEnrollmentService.RecoveryBatch> replace(
            @AuthenticationPrincipal UserPrincipal caller, @RequestBody @Valid CodeRequest request) {
        throttle(RateLimitProperties.MFA_REPLACE, caller);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(enrollment.replace(caller, request.code()));
    }

    private void throttle(String policy, UserPrincipal caller) {
        rateLimits.checkRateLimit(policy, "user:" + caller.getId());
    }

    record StartRequest(@Size(min = 1) @MaxUtf8Bytes(MaxUtf8Bytes.BCRYPT_MAX) String password) {
        @Override
        public String toString() {
            return "StartRequest[password=redacted]";
        }
    }

    record ConfirmRequest(@NotNull @Pattern(regexp = UUID_PATTERN) String enrollmentId,
                          @NotNull @Pattern(regexp = TOTP) String code) {
        @Override
        public String toString() {
            return "ConfirmRequest[code=redacted]";
        }
    }

    record CodeRequest(@NotNull @Pattern(regexp = TOTP) String code) {
        @Override
        public String toString() {
            return "CodeRequest[code=redacted]";
        }
    }
}
