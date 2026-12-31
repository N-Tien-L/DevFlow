package io.devflow.gitci.internal;

import jakarta.servlet.http.HttpServletRequest;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** Applies transport limits before either GitHub webhook verifies its dedicated HMAC. */
@RestController
class GitHubWebhookController {
    private static final String MANUAL_PATH = "/api/v1/gitci/webhook/github";
    private static final String APP_PATH = "/api/v1/gitci/webhook/github-app";
    private static final String MANUAL_METRIC = "devflow.gitci.webhook";
    private static final String APP_METRIC = "devflow.gitci.app.webhook";

    private final GitHubWebhookProperties properties;
    private final GitHubWebhookService service;
    private final GitHubAppWebhook app;
    private final Semaphore inFlight;
    private final MeterRegistry metrics;
    private final WebhookQuota quota = new WebhookQuota();
    private final WebhookQuota appQuota = new WebhookQuota();

    GitHubWebhookController(GitHubWebhookProperties properties, GitHubWebhookService service, GitHubAppWebhook app,
                            MeterRegistry metrics) {
        this.properties = properties;
        this.service = service;
        this.app = app;
        this.inFlight = new Semaphore(properties.getMaxInFlight());
        this.metrics = metrics;
    }

    @PostMapping(MANUAL_PATH)
    ResponseEntity<?> receive(HttpServletRequest request) {
        return receive(request, false);
    }

    @PostMapping(APP_PATH)
    ResponseEntity<?> receiveApp(HttpServletRequest request) {
        return receive(request, true);
    }

    private ResponseEntity<?> receive(HttpServletRequest request, boolean appRoute) {
        String path = appRoute ? APP_PATH : MANUAL_PATH;
        String metric = appRoute ? APP_METRIC : MANUAL_METRIC;
        boolean enabled = appRoute ? app.enabled() : properties.isEnabled();
        WebhookQuota routeQuota = appRoute ? appQuota : quota;
        if (!enabled) return problem(path, metric, 503, "WEBHOOK_UNAVAILABLE");
        if (!routeQuota.allow(request.getRemoteAddr())) return problem(path, metric, 429, "WEBHOOK_RATE_LIMITED");
        if (!inFlight.tryAcquire()) return problem(path, metric, 503, "WEBHOOK_UNAVAILABLE");
        Timer.Sample sample = Timer.start(metrics);
        try {
            validateMedia(request);
            UUID manualId = appRoute ? null : manualSelector(request);
            if (request.getContentLengthLong() > properties.getMaxBodyBytes())
                throw new WebhookFailure(413, "WEBHOOK_TOO_LARGE");
            byte[] body = request.getInputStream().readNBytes(properties.getMaxBodyBytes() + 1);
            if (body.length > properties.getMaxBodyBytes()) throw new WebhookFailure(413, "WEBHOOK_TOO_LARGE");
            String signature = singleHeader(request, "X-Hub-Signature-256", false);
            String delivery = singleHeader(request, "X-GitHub-Delivery", true);
            String event = singleHeader(request, "X-GitHub-Event", true);
            boolean ping;
            String outcome;
            if (appRoute) {
                var result = app.receive(signature, delivery, event, body, request.getQueryString() != null);
                ping = result == GitHubWebhookService.AppOutcome.PING;
                outcome = result.name().toLowerCase(java.util.Locale.ROOT);
            } else {
                ping = service.receive(manualId, signature, delivery, event, body) == 200;
                outcome = ping ? "ping" : "no_content";
            }
            metrics.counter(metric + ".requests", "outcome", outcome, "code", "none").increment();
            return ping ? ResponseEntity.ok(Map.of("status", "ok")) : ResponseEntity.noContent().build();
        } catch (WebhookFailure ex) {
            if (appRoute && ex.status == 401) app.logRejection();
            return problem(path, metric, ex.status, ex.code);
        } catch (IOException ex) {
            return problem(path, metric, 400, "WEBHOOK_INVALID_BODY");
        } catch (RuntimeException ex) {
            return problem(path, metric, 500, "WEBHOOK_ERROR");
        } finally {
            sample.stop(metrics.timer(metric + ".duration"));
            inFlight.release();
        }
    }

    private static UUID manualSelector(HttpServletRequest request) {
        Map<String, String[]> parameters = request.getParameterMap();
        if (parameters.size() != 1 || !parameters.containsKey("repositoryId")
                || parameters.get("repositoryId").length != 1)
            throw new WebhookFailure(400, "WEBHOOK_INVALID_SELECTOR");
        try {
            String selector = parameters.get("repositoryId")[0];
            UUID id = UUID.fromString(selector);
            if (!id.toString().equalsIgnoreCase(selector)) throw new IllegalArgumentException();
            return id;
        } catch (IllegalArgumentException ex) {
            throw new WebhookFailure(400, "WEBHOOK_INVALID_SELECTOR");
        }
    }

    private static String singleHeader(HttpServletRequest request, String name, boolean later) {
        List<String> values = Collections.list(request.getHeaders(name));
        if (values.size() != 1) {
            if (!later) return null;
            // Validate event metadata only after authentication, by supplying an invalid value.
            return "";
        }
        return values.get(0);
    }

    private static void validateMedia(HttpServletRequest request) {
        String encoding = request.getHeader(HttpHeaders.CONTENT_ENCODING);
        if (encoding != null && !encoding.equalsIgnoreCase("identity"))
            throw new WebhookFailure(415, "WEBHOOK_UNSUPPORTED_MEDIA");
        try {
            MediaType type = MediaType.parseMediaType(request.getContentType());
            if (!MediaType.APPLICATION_JSON.isCompatibleWith(type)
                    || (type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset())))
                throw new IllegalArgumentException();
        } catch (RuntimeException ex) { throw new WebhookFailure(415, "WEBHOOK_UNSUPPORTED_MEDIA"); }
    }

    private ResponseEntity<ProblemDetail> problem(String path, String metric, int status, String code) {
        metrics.counter(metric + ".requests", "outcome", "rejected", "code", code).increment();
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(HttpStatusCode.valueOf(status), "Webhook request could not be processed.");
        detail.setProperty("code", code);
        detail.setProperty("timestamp", Instant.now());
        detail.setProperty("correlationId", org.slf4j.MDC.get("correlationId"));
        detail.setInstance(java.net.URI.create(path));
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (status == 429 || status == 503) response.header(HttpHeaders.RETRY_AFTER, "5");
        return response.body(detail);
    }
}
