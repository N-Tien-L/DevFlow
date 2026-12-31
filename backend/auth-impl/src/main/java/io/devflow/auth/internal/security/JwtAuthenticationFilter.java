package io.devflow.auth.internal.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.support.LogMasking;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Filter that intercepts incoming HTTP requests, extracts the Bearer JWT token from
 * the {@code Authorization} header, validates it, and sets the authenticated
 * {@link UserPrincipal} into the Spring {@link SecurityContextHolder}.
 *
 * <p>A token that is malformed, expired, badly signed, revoked or not an access token leaves the request
 * unauthenticated (401 from the entry point). When the revocation state cannot be read (database unavailable), the
 * filter fails closed with 503 {@code AUTHENTICATION_UNAVAILABLE} instead (T-050), so clients keep valid sessions.
 */
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);
    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    static final long UNAVAILABLE_RETRY_AFTER_SECONDS = 30L;

    private final JwtTokenProvider tokenProvider;
    private final SessionRevocationService sessionRevocationService;
    private final ObjectMapper objectMapper;

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, SessionRevocationService sessionRevocationService,
                                   ObjectMapper objectMapper) {
        this.tokenProvider = tokenProvider;
        this.sessionRevocationService = sessionRevocationService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if ("GET".equals(request.getMethod())) {
            String prefix = request.getContextPath() + "/api/v1/gitci/github-app/";
            return (prefix + "setup").equals(request.getRequestURI())
                    || (prefix + "callback").equals(request.getRequestURI());
        }
        String webhook = request.getContextPath() + "/api/v1/gitci/webhook/github";
        return "POST".equals(request.getMethod()) && (webhook.equals(request.getRequestURI())
                || (webhook + "-app").equals(request.getRequestURI()));
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        boolean revocationUnknown = false;
        try {
            String jwt = resolveToken(request);
            // Personal access tokens (dfp_...) are handled by PersonalAccessTokenAuthenticationFilter on MCP
            // paths only; they are never accepted as a JWT.
            if (StringUtils.hasText(jwt) && !PersonalAccessTokenAuthenticationFilter.isPersonalAccessToken(jwt)
                    && tokenProvider.validateToken(jwt)) {
                String tokenType = tokenProvider.getTokenTypeFromToken(jwt);
                // Only allow access tokens for general API request authentication
                if ("access".equalsIgnoreCase(tokenType) || tokenType == null) {
                    var claims = tokenProvider.getClaims(jwt);
                    UUID userId = UUID.fromString(claims.getSubject());
                    String email = claims.get("email", String.class);
                    int tokenVersion = JwtTokenProvider.tokenVersion(claims);
                    Boolean revoked = null;
                    try {
                        revoked = sessionRevocationService.isRevoked(userId, tokenVersion);
                    } catch (RuntimeException lookupFailure) {
                        // Answered after this try, so a failed write of the 503 never falls through to the chain.
                        log.error("Session revocation lookup failed: {}", LogMasking.describeFailure(lookupFailure));
                        revocationUnknown = true;
                    }
                    if (Boolean.TRUE.equals(revoked)) {
                        // Signed out by a password reset: leave the request unauthenticated (401).
                        log.debug("Access token for user {} predates the last password change", userId);
                        filterChain.doFilter(request, response);
                        return;
                    }
                    if (Boolean.FALSE.equals(revoked)) {
                        UserPrincipal principal = UserPrincipal.fromAccessJwt(userId, email, tokenVersion,
                                JwtTokenProvider.sessionId(claims));
                        UsernamePasswordAuthenticationToken authentication =
                                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
                        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                        SecurityContextHolder.getContext().setAuthentication(authentication);
                    }
                } else {
                    log.debug("Token presented is of type '{}', not 'access'. Ignoring for authentication.", tokenType);
                }
            }
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context: {}",
                    LogMasking.describeFailure(ex));
        }

        if (revocationUnknown) {
            // The revocation state is unknown: fail closed, but do not log the user out with a 401 (T-050).
            writeUnavailable(request, response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    /** Same ProblemDetail shape as {@link PersonalAccessTokenAuthenticationFilter}; no internal detail. */
    private void writeUnavailable(HttpServletRequest request, HttpServletResponse response) throws IOException {
        int status = HttpServletResponse.SC_SERVICE_UNAVAILABLE;
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(UNAVAILABLE_RETRY_AFTER_SECONDS));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", "Service Unavailable");
        body.put("status", status);
        body.put("detail", "Authentication is temporarily unavailable. Please retry.");
        body.put("instance", request.getRequestURI());
        body.put("code", "AUTHENTICATION_UNAVAILABLE");
        body.put("timestamp", Instant.now().toString());
        body.put("retryAfterSeconds", UNAVAILABLE_RETRY_AFTER_SECONDS);
        String correlationId = MDC.get("correlationId");
        if (correlationId != null) {
            body.put("correlationId", correlationId);
        }
        objectMapper.writeValue(response.getOutputStream(), body);
    }

    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader(AUTHORIZATION_HEADER);
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith(BEARER_PREFIX)) {
            return bearerToken.substring(BEARER_PREFIX.length()).trim();
        }
        return null;
    }
}
