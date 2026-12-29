package io.devflow.auth.internal;

import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.UserPrincipal;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/me/sessions")
public class BrowserSessionController {

    private final BrowserSessionService sessions;
    private final RateLimiterService rateLimits;

    BrowserSessionController(BrowserSessionService sessions, RateLimiterService rateLimits) {
        this.sessions = sessions;
        this.rateLimits = rateLimits;
    }

    @GetMapping
    ResponseEntity<BrowserSessionService.SessionPage> list(@AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "20") int limit, @RequestParam(required = false) String cursor) {
        rateLimits.checkRateLimit(RateLimitProperties.SESSION_LIST, principal.getId().toString());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sessions.list(principal, limit, cursor));
    }

    @DeleteMapping
    ResponseEntity<Void> revokeOthers(@AuthenticationPrincipal UserPrincipal principal) {
        rateLimits.checkRateLimit(RateLimitProperties.SESSION_REVOKE, principal.getId().toString());
        sessions.revokeOthers(principal);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @DeleteMapping("/{sessionId}")
    ResponseEntity<Void> revoke(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String sessionId) {
        rateLimits.checkRateLimit(RateLimitProperties.SESSION_REVOKE, principal.getId().toString());
        sessions.revoke(principal, parseFamilyId(sessionId));
        return ResponseEntity.noContent().build();
    }

    private static UUID parseFamilyId(String value) {
        if (value.length() == 36) {
            try {
                UUID id = UUID.fromString(value);
                if (id.toString().equalsIgnoreCase(value)) {
                    return id;
                }
            } catch (IllegalArgumentException invalid) {
                // Use the same validation error for any noncanonical identifier.
            }
        }
        throw new AuthProblemException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid session identifier.");
    }
}
