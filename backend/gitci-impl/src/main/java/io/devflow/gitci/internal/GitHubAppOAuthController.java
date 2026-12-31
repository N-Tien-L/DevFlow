package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppOAuthConfig.ROOT;
import static io.devflow.gitci.internal.GitHubAppOAuthConfig.random;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.gitci.internal.GitHubAppOAuthService.Failure;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class GitHubAppOAuthController {
    private static final String RETURN = "/github-app/return";
    private static final String BROWSER = "__Host-df-app-browser";
    private static final String HANDOFF = "__Host-df-app-handoff";
    private static final String GRANT = "__Host-df-app-grant";
    private static final String PREFIX = "/api/v1/gitci/workspaces/{workspaceId}/github-app";
    private static final String DRAFT_GRANT = "/api/v1/gitci/tasks/{taskId}/draft-pr-grant";
    private final GitHubAppOAuthService service;
    private final GitHubAppOAuthConfig config;
    private final GitHubAppConnections connections;
    private final MeterRegistry metrics;
    private final GitCiReadRateLimiter actorQuota = new GitCiReadRateLimiter(20, 60);
    private final GitCiReadRateLimiter callbackQuota = new GitCiReadRateLimiter(30, 60);

    GitHubAppOAuthController(GitHubAppOAuthService service, GitHubAppOAuthConfig config, MeterRegistry metrics,
                             GitHubAppConnections connections) {
        this.connections = connections;
        this.service = service;
        this.config = config;
        this.metrics = metrics;
    }

    record Step(UUID workspaceId, String url) {
        @Override public String toString() { return "GitHub App step"; }
    }

    @PostMapping("/api/v1/gitci/workspaces/{workspaceId}/github-app/start")
    ResponseEntity<Step> start(@PathVariable("workspaceId") UUID workspace, HttpServletRequest request) {
        UUID actor = actor(request);
        String existing = single(request, "existing");
        if (existing != null && !"true".equals(existing) && !"false".equals(existing)) throw Failure.invalid();
        String browser = random();
        var step = service.start(actor, workspace, browser, "true".equals(existing));
        return headers(HttpStatus.OK).header(HttpHeaders.SET_COOKIE, cookie(BROWSER, browser),
                cookie(HANDOFF, ""), cookie(GRANT, "")).body(new Step(workspace, step.url()));
    }

    @PostMapping(DRAFT_GRANT)
    ResponseEntity<Step> draftGrant(@PathVariable("taskId") UUID taskId,
                                    @RequestBody(required = false) JsonNode body, HttpServletRequest request) {
        UUID actor = actor(request);
        UUID pipeline = pipelineId(request, body);
        String browser = random();
        var step = service.startDraft(actor, taskId, pipeline, browser);
        return headers(HttpStatus.OK).header(HttpHeaders.SET_COOKIE,
                        cookie(BROWSER, browser, 900), cookie(HANDOFF, ""), cookie(GRANT, ""))
                .body(new Step(step.workspaceId(), step.url()));
    }

    @GetMapping(ROOT + "setup")
    ResponseEntity<Void> setup(HttpServletRequest request) { return callback(request, true); }

    @GetMapping(ROOT + "callback")
    ResponseEntity<Void> oauth(HttpServletRequest request) { return callback(request, false); }

    private ResponseEntity<Void> callback(HttpServletRequest request, boolean setup) {
        Timer.Sample sample = Timer.start(metrics);
        String outcome = "unavailable";
        try {
            callbackQuota.check(UUID.nameUUIDFromBytes(request.getRemoteAddr().getBytes(StandardCharsets.UTF_8)));
            if (!config.enabled) return redirect("DISABLED");
            String state = opaque(single(request, "state"));
            String code = single(request, "code");
            boolean pending = setup && "request".equals(single(request, "setup_action"));
            boolean cancel = pending || single(request, "error") != null;
            if (!setup && !cancel && (code == null || !code.matches("[a-zA-Z0-9._~-]{1,512}"))) {
                throw Failure.invalid();
            }
            String handoff = service.accept(state, readCookie(request, BROWSER), setup, setup ? "" : code, cancel);
            if (cancel) {
                outcome = pending ? "pending" : "cancelled";
                return redirect(pending ? "PENDING" : "CANCELLED");
            }
            outcome = "ok";
            return headers(HttpStatus.SEE_OTHER).location(URI.create(RETURN))
                    .header(HttpHeaders.SET_COOKIE, cookie(HANDOFF, handoff)).build();
        } catch (GitCiReadException limited) {
            outcome = "limited";
            return headers(HttpStatus.SEE_OTHER).location(URI.create(RETURN + "?error=RATE_LIMITED"))
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(limited.retryAfterSeconds())).build();
        } catch (Failure | WorkspaceWriteDeniedException invalid) {
            outcome = "invalid";
            return redirect("INVALID");
        } catch (RuntimeException unavailable) {
            logFailure(unavailable);
            return redirect("UNAVAILABLE");
        } finally {
            sample.stop(metrics.timer("gitci.github.app.callback", "step", setup ? "setup" : "oauth", "outcome", outcome));
        }
    }

    @PostMapping(ROOT + "continue")
    ResponseEntity<Step> resume(HttpServletRequest request) {
        UUID actor = actor(request);
        var result = service.resumeWithTtl(actor, readCookie(request, BROWSER), readCookie(request, HANDOFF));
        var response = headers(HttpStatus.OK).header(HttpHeaders.SET_COOKIE, cookie(HANDOFF, ""));
        if (result.grant() != null) {
            response.header(HttpHeaders.SET_COOKIE, cookie(GRANT, result.grant(), result.grantMaxAge()));
        }
        return response.body(new Step(result.workspaceId(), result.url()));
    }

    private GitHubAppOAuthService.Access access(UUID workspace, HttpServletRequest request) {
        return new GitHubAppOAuthService.Access(actor(request), workspace,
                readCookie(request, BROWSER), readCookie(request, GRANT));
    }

    @GetMapping(PREFIX + "/installations")
    ResponseEntity<?> installations(@PathVariable("workspaceId") UUID workspace, HttpServletRequest request) {
        return headers(HttpStatus.OK).body(connections.installations(access(workspace, request)));
    }

    @GetMapping(PREFIX + "/repositories")
    ResponseEntity<?> repositories(@PathVariable("workspaceId") UUID workspace,
                                   @RequestParam("installationId") long installation, HttpServletRequest request) {
        return headers(HttpStatus.OK).body(connections.repositories(access(workspace, request), installation));
    }

    @PostMapping(PREFIX + "/cancel")
    ResponseEntity<Void> cancel(@PathVariable("workspaceId") UUID workspace, HttpServletRequest request) {
        service.cancel(access(workspace, request));
        return headers(HttpStatus.NO_CONTENT).header(HttpHeaders.SET_COOKIE,
                cookie(GRANT, ""), cookie(BROWSER, ""), cookie(HANDOFF, "")).build();
    }

    @PostMapping(PREFIX + "/connections")
    ResponseEntity<?> save(@PathVariable("workspaceId") UUID workspace,
                           @Valid @RequestBody GitHubAppConnections.Selection selection, HttpServletRequest request) {
        var result = connections.save(access(workspace, request), selection);
        return headers(HttpStatus.OK).header(HttpHeaders.SET_COOKIE, cookie(GRANT, ""), cookie(BROWSER, "")).body(result);
    }

    @PostMapping(PREFIX + "/connections/{repositoryId}/manual")
    ResponseEntity<?> manual(@PathVariable("workspaceId") UUID workspace,
                             @PathVariable("repositoryId") UUID repository, HttpServletRequest request) {
        UUID actor = actor(request, connections.recoveryOrigin());
        return headers(HttpStatus.OK).body(connections.rollback(actor, workspace, repository));
    }

    private static UUID pipelineId(HttpServletRequest request, JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 1 || !body.has("pipelineId")) {
            throw Failure.invalid();
        }
        JsonNode value = body.get("pipelineId");
        if (!value.isTextual()) throw Failure.invalid();
        String text = value.textValue();
        if (!text.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            throw Failure.invalid();
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException invalid) {
            throw Failure.invalid();
        }
    }

    private UUID actor(HttpServletRequest request) {
        if (!config.enabled) throw new Failure(404, "GITHUB_APP_DISABLED", 0);
        return actor(request, config.origin);
    }

    private UUID actor(HttpServletRequest request, String allowedOrigin) {
        String origin = singleHeader(request, "Origin");
        String site = singleHeader(request, "Sec-Fetch-Site");
        if ((origin != null && !allowedOrigin.equals(origin)) || (site != null && !"same-origin".equals(site))) {
            throw Failure.denied();
        }
        Principal principal = request.getUserPrincipal();
        if (!(principal instanceof Authentication auth) || !auth.isAuthenticated()
                || !(auth.getPrincipal() instanceof AuthenticatedActor actor)) throw Failure.denied();
        actorQuota.check(actor.userId());
        return actor.userId();
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        var headers = request.getHeaders(name);
        if (!headers.hasMoreElements()) return null;
        String value = headers.nextElement();
        if (headers.hasMoreElements()) throw Failure.denied();
        return value;
    }

    private static String single(HttpServletRequest request, String key) {
        String[] values = request.getParameterValues(key);
        if (values == null) return null;
        if (values.length != 1) throw Failure.invalid();
        return values[0];
    }

    private static String opaque(String value) {
        if (value == null || !value.matches("[a-zA-Z0-9_-]{43}")) throw Failure.invalid();
        return value;
    }

    private static String readCookie(HttpServletRequest request, String name) {
        String value = null;
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (!cookie.getName().equals(name)) continue;
                if (value != null) throw Failure.invalid();
                value = cookie.getValue();
            }
        }
        return opaque(value);
    }

    private static String cookie(String name, String value) {
        return cookie(name, value, 600);
    }

    private static String cookie(String name, String value, int maxAge) {
        return ResponseCookie.from(name, value).httpOnly(true).secure(true).sameSite("Lax").path("/")
                .maxAge(value.isEmpty() ? 0 : maxAge).build().toString();
    }

    private static ResponseEntity.BodyBuilder headers(HttpStatusCode status) {
        return ResponseEntity.status(status).header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer");
    }

    private static ResponseEntity<Void> redirect(String error) {
        return headers(HttpStatus.SEE_OTHER).location(URI.create(RETURN + "?error=" + error)).build();
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handle(Exception exception) {
        Failure failure;
        if (exception instanceof Failure known) failure = known;
        else if (exception instanceof GitCiReadException controlled) {
            Long retryAfter = controlled.retryAfterSeconds();
            int retryAfterSeconds = retryAfter == null ? 0 : retryAfter.intValue();
            if (controlled.status() == HttpStatus.TOO_MANY_REQUESTS) {
                failure = new Failure(429, "GITHUB_APP_RATE_LIMITED", retryAfterSeconds);
            } else {
                failure = new Failure(controlled.status().value(), controlled.code(), retryAfterSeconds);
            }
        } else if (exception instanceof WorkspaceWriteDeniedException) failure = Failure.denied();
        else if (exception instanceof org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
                || exception instanceof org.springframework.http.converter.HttpMessageNotReadableException
                || exception instanceof org.springframework.web.bind.MethodArgumentNotValidException
                || exception instanceof org.springframework.web.bind.MissingServletRequestParameterException) {
            failure = Failure.invalid();
        } else {
            logFailure(exception);
            failure = new Failure(503, "GITHUB_APP_UNAVAILABLE", 5);
        }
        var detail = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(failure.status),
                "GitHub App request could not be completed. Check repository settings.");
        detail.setProperty("code", failure.code);
        var response = headers(HttpStatusCode.valueOf(detail.getStatus()));
        if (failure.retry > 0) response.header(HttpHeaders.RETRY_AFTER, Integer.toString(failure.retry));
        return response.body(detail);
    }

    private static void logFailure(Exception ex) {
        LoggerFactory.getLogger(GitHubAppOAuthController.class).warn(
                "GitHub App authorization unavailable correlationId={} exceptionType={}",
                MDC.get("correlationId"), ex.getClass().getSimpleName());
    }
}
