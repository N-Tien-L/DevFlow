package io.devflow.split;

import io.devflow.auth.internal.PersonalAccessTokenService;
import io.devflow.auth.internal.exception.RateLimitExceededException;
import io.devflow.split.auth.LiveInternalAuthDecisionService;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The private check of a personal access token for MCP. Only the gateway may ask, and only it ever sees the token. */
@RestController
final class AuthMcpTokens {
    static final String PATH = "/internal/auth/mcp-token";
    /** Tokens have no scope column. Every one of them means MCP and nothing else. */
    private static final List<String> SCOPES = List.of("mcp");
    private static final Logger log = LoggerFactory.getLogger(AuthMcpTokens.class);

    private final SplitRuntimeEndpoints endpoints;
    private final LiveInternalAuthDecisionService auth;
    private final PersonalAccessTokenService tokens;
    private final McpApproval approval;

    AuthMcpTokens(SplitRuntimeEndpoints endpoints, LiveInternalAuthDecisionService auth,
            PersonalAccessTokenService tokens, McpApproval approval) {
        this.endpoints = endpoints;
        this.auth = auth;
        this.tokens = tokens;
        this.approval = approval;
    }

    @GetMapping(PATH)
    ResponseEntity<?> check(HttpServletRequest request) {
        var gateway = endpoints.verifyGateway(request,
                Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
        if (gateway.status() != 200) {
            return problem(gateway.status(), gateway.code(), null);
        }
        String authorization = RequestSignature.single(request, HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith("Bearer " + SplitAuthHeaders.PAT_PREFIX)) {
            return problem(401, "INVALID_ACCESS_TOKEN", null);
        }
        Instant deadline = gateway.expiresAt();
        if (!auth.readyBefore(deadline)) {
            return unavailable();
        }
        request.setAttribute(AuthOwnerConfiguration.DEADLINE, deadline);
        try {
            var token = tokens.authenticate(authorization.substring("Bearer ".length()),
                    SplitRuntimeEndpoints.clientAddress(request), approval);
            if (!Instant.now().isBefore(deadline)) {
                return unavailable();
            }
            return token.<ResponseEntity<?>>map(owner -> ResponseEntity.ok()
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(Map.of("actorUserId", owner.userId(), "tokenId", owner.tokenId(), "scopes", SCOPES,
                            "expiresAt", deadline.toString())))
                    .orElseGet(() -> problem(401, "INVALID_ACCESS_TOKEN", null));
        } catch (RateLimitExceededException limited) {
            return problem(429, "RATE_LIMIT_EXCEEDED", limited.getRetryAfterSeconds());
        } catch (RuntimeException failure) {
            // The message may repeat request data.
            log.error("Access token check failed: {}", failure.getClass().getSimpleName());
            return unavailable();
        }
    }

    private static ResponseEntity<?> unavailable() {
        return problem(503, "AUTHENTICATION_UNAVAILABLE", 30L);
    }

    private static ResponseEntity<?> problem(int status, String code, Long retryAfterSeconds) {
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (retryAfterSeconds != null) {
            response.header(HttpHeaders.RETRY_AFTER, retryAfterSeconds.toString());
        }
        return response.body(Map.of("type", "about:blank", "status", status, "code", code));
    }
}
