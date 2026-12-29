package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.AuthRestConfiguration;
import io.devflow.auth.internal.AuthRestConfiguration.CommitDeadline;
import io.devflow.auth.internal.PersonalAccessTokenService;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.security.JwtAuthenticationEntryPoint;
import io.devflow.auth.internal.security.JwtProperties;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.workspace.BoardAuditSource;
import io.devflow.auth.internal.workspace.DefaultBoardCheck;
import io.devflow.split.auth.AsymmetricSplitJwtVerifier;
import io.devflow.split.auth.LiveInternalAuthDecisionService;
import io.devflow.split.auth.SplitAuthJdbcSessionVerifier;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.IOException;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.slf4j.MDC;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Import(AuthRestConfiguration.class)
@PropertySource("classpath:split-auth.properties")
class AuthOwnerConfiguration {

    static final String DEADLINE = AuthOwnerConfiguration.class.getName() + ".deadline";
    private static final String AUTH = "/api/v1/auth";
    private static final String MOBILE_AUTHORIZE = AUTH + "/oauth/mobile/authorize";
    private static final Set<String> PUBLIC_PATHS = Set.of(AUTH + "/login", AUTH + "/refresh", AUTH + "/logout",
            AUTH + "/providers", AUTH + "/oauth/github/authorize", AUTH + "/oauth/github/callback",
            AUTH + "/oauth/exchange", AUTH + "/oauth/mobile/exchange", AUTH + "/mfa/challenge/verify",
            AUTH + "/register", AUTH + "/verify-email", AUTH + "/resend-verification",
            AUTH + "/forgot-password", AUTH + "/reset-password", AUTH + "/invitations/preview");
    private static final String AUTH_UNAVAILABLE = "AUTHENTICATION_UNAVAILABLE";

    @Bean
    Clock authClock() {
        return Clock.systemUTC();
    }

    @Bean
    AsymmetricSplitJwtVerifier authSplitJwt(Clock clock, Environment environment, JwtProperties properties) {
        properties.setAccessTokenExpirationMs(AsymmetricSplitJwtVerifier.ACCESS_TTL.toMillis());
        return AsymmetricSplitJwtVerifier.fromKeyFiles(clock,
                environment.getProperty("DEVFLOW_SPLIT_JWT_KEY_ID"),
                environment.getProperty("DEVFLOW_SPLIT_JWT_PRIVATE_KEY_FILE"),
                environment.getProperty("DEVFLOW_SPLIT_JWT_PUBLIC_KEY_FILE"));
    }

    @Bean
    LiveInternalAuthDecisionService liveAuthDecisions(AsymmetricSplitJwtVerifier jwt, DataSource source,
            JwtProperties jwtProperties, Clock clock, Environment environment) {
        var sessions = new SplitAuthJdbcSessionVerifier(source, jwtProperties.getRefreshReuseGrace(), Set.of());
        var redis = LiveInternalAuthDecisionService.redisProbe(
                environment.getProperty("REDIS_HOST", "redis"),
                environment.getProperty("REDIS_PORT", Integer.class, 6379),
                environment.getProperty("REDIS_PASSWORD_FILE"));
        return new LiveInternalAuthDecisionService(jwt, sessions, redis, clock);
    }

    @Bean
    AuthMcpTokens authMcpTokens(SplitRuntimeEndpoints endpoints, LiveInternalAuthDecisionService auth,
            PersonalAccessTokenService tokens, Environment environment) {
        return new AuthMcpTokens(endpoints, auth, tokens, McpApproval.parse(environment.getProperty(McpApproval.SETTING)));
    }

    @Bean
    WebMvcConfigurer authPrincipalArgumentResolver() {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new AuthenticationPrincipalArgumentResolver());
            }
        };
    }

    @Bean
    DefaultBoardCheck authDefaultBoardCheck(Environment env, AuthMetrics metrics) {
        return new BoardReadsDefaultBoardCheck(boardReads(env), AuthOwnerConfiguration::currentDeadline, metrics);
    }

    @Bean
    BoardAuditSource authBoardAuditSource(Environment env, AuthMetrics metrics) {
        return new BoardReadsAuditSource(boardReads(env), AuthOwnerConfiguration::currentDeadline, metrics);
    }

    /** {@link Management} stops the workers before the connection pool closes. */
    @Bean(destroyMethod = "")
    ErasureJobs erasureJobs(Environment env, DataSource data, Clock clock, MeterRegistry meters) {
        var calls = new ErasureCalls(internalKey(env), readsUrl(env));
        return new ErasureJobs(data, calls::erase, clock, env.getProperty("devflow.split.erasure.second-pass-delay",
                Duration.class, ErasureJobs.SECOND_PASS_DELAY), meters).start();
    }

    private static ScopedReads boardReads(Environment env) {
        return new ScopedReads("auth", internalKey(env), readsUrl(env));
    }

    private static byte[] internalKey(Environment env) {
        return SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                System.getenv("SPLIT_INTERNAL_SECRET_FILE")));
    }

    private static Function<String, String> readsUrl(Environment env) {
        return owner -> env.getProperty("devflow.split." + owner + "-reads-url", "http://" + owner + ":8083");
    }

    private static Instant currentDeadline() {
        return requestDeadline(RequestContextHolder.currentRequestAttributes());
    }

    private static Instant requestDeadline(RequestAttributes attributes) {
        return attributes.getAttribute(DEADLINE, RequestAttributes.SCOPE_REQUEST) instanceof Instant deadline
                ? deadline : Instant.MIN;
    }

    @Bean
    CommitDeadline authCommitDeadline() {
        return () -> {
            var attributes = RequestContextHolder.getRequestAttributes();
            if (attributes != null && !Instant.now().isBefore(requestDeadline(attributes))) {
                throw new AuthProblemException(HttpStatus.SERVICE_UNAVAILABLE, AUTH_UNAVAILABLE,
                        "The authentication request expired. Please try again.");
            }
        };
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> authGatewayAuthentication(SplitRuntimeEndpoints endpoints,
            LiveInternalAuthDecisionService auth, ObjectMapper mapper) {
        var entryPoint = new JwtAuthenticationEntryPoint(mapper);
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                String path = request.getRequestURI();
                long maxSeconds = !"GET".equals(request.getMethod()) || path.startsWith(AUTH + "/oauth/")
                        || SplitRuntimeEndpoints.AUDIT_EXPORT_PATH.equals(path) ? 10 : 2;
                var envelope = endpoints.verifyGateway(request, Instant.now().plusSeconds(maxSeconds));
                if (envelope.status() != 200) {
                    problem(request, response, mapper, envelope.status(), envelope.code());
                    return;
                }
                String client = SplitRuntimeEndpoints.clientAddress(request);
                if (client == null || client.isBlank()) {
                    problem(request, response, mapper, 403, "FORGED_INTERNAL_CALLER");
                    return;
                }

                String correlation = correlationId(request);
                response.setHeader("X-Correlation-Id", correlation);
                try (var ignored = MDC.putCloseable("correlationId", correlation)) {
                    var deadline = envelope.expiresAt();
                    UsernamePasswordAuthenticationToken authentication = null;
                    boolean optionalBearer = MOBILE_AUTHORIZE.equals(path);
                    boolean noBearerRequired = PUBLIC_PATHS.contains(path)
                            || (optionalBearer && request.getHeader(HttpHeaders.AUTHORIZATION) == null);
                    if (noBearerRequired) {
                        if (!auth.readyBefore(deadline)) {
                            problem(request, response, mapper, 503, AUTH_UNAVAILABLE);
                            return;
                        }
                    } else {
                        String access = bearer(request);
                        if (access == null) {
                            entryPoint.commence(request, response, null);
                            return;
                        }
                        var session = auth.authenticateLocal(access, deadline);
                        if (session.status() == 401) {
                            problem(request, response, mapper, 401, session.code());
                            return;
                        }
                        if (session.status() != 200) {
                            problem(request, response, mapper, 503, AUTH_UNAVAILABLE);
                            return;
                        }
                        var claims = session.claims();
                        var principal = UserPrincipal.fromAccessJwt(claims.userId(), Objects.requireNonNullElse(claims.email(), ""),
                                claims.tokenVersion(), claims.sessionId());
                        authentication = UsernamePasswordAuthenticationToken.authenticated(
                                principal, null, principal.getAuthorities());
                        if (claims.expiresAt().isBefore(deadline)) {
                            deadline = claims.expiresAt();
                        }
                    }
                    request.setAttribute(DEADLINE, deadline);
                    dispatch(request, response, chain, client, authentication);
                }
            }
        });
        registration.addUrlPatterns(AUTH, AUTH + "/*", "/api/v1/workspaces/*",
                "/api/v1/audit-logs", "/api/v1/audit-logs/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    private static void dispatch(HttpServletRequest request, HttpServletResponse response, FilterChain chain,
            String address, UsernamePasswordAuthenticationToken authenticated) throws IOException, ServletException {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        SecurityContextHolder.setContext(context);
        try (var user = authenticated == null ? null
                : MDC.putCloseable("userId", ((UserPrincipal) authenticated.getPrincipal()).getId().toString())) {
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override public String getRemoteAddr() { return address; }
                @Override public Principal getUserPrincipal() { return authenticated; }
            }, new HttpServletResponseWrapper(response) {
                @Override
                public void addHeader(String name, String value) {
                    if (HttpHeaders.CACHE_CONTROL.equalsIgnoreCase(name)) {
                        super.setHeader(name, value);
                    } else {
                        super.addHeader(name, value);
                    }
                }
            });
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static String bearer(HttpServletRequest request) {
        var headers = request.getHeaders(HttpHeaders.AUTHORIZATION);
        if (!headers.hasMoreElements()) {
            return null;
        }
        String value = headers.nextElement();
        return !headers.hasMoreElements() && value.regionMatches(true, 0, "Bearer ", 0, 7)
                && !value.substring(7).isBlank() ? value.substring(7).strip() : null;
    }

    private static String correlationId(HttpServletRequest request) {
        String value = request.getHeader("X-Correlation-Id");
        if (value != null && value.length() == 36) {
            try {
                return UUID.fromString(value).toString();
            } catch (IllegalArgumentException malformed) {
                // Generate an ID rather than put unchecked request data into the logs.
            }
        }
        return UUID.randomUUID().toString();
    }

    private static void problem(HttpServletRequest request, HttpServletResponse response, ObjectMapper mapper,
                                int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var body = new LinkedHashMap<String, Object>();
        body.put("type", "about:blank");
        body.put("title", HttpStatus.valueOf(status).getReasonPhrase());
        body.put("status", status);
        body.put("detail", switch (status) {
            case 401 -> "Your sign-in is no longer valid. Please sign in again.";
            case 403 -> "Access is denied.";
            default -> "Authentication is temporarily unavailable. Please retry.";
        });
        body.put("instance", request.getRequestURI());
        body.put("code", code);
        body.put("timestamp", Instant.now().toString());
        if (status == 503) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "30");
            body.put("retryAfterSeconds", 30);
        }
        String correlation = MDC.get("correlationId");
        if (correlation != null) {
            body.put("correlationId", correlation);
        }
        mapper.writeValue(response.getOutputStream(), body);
    }
}
