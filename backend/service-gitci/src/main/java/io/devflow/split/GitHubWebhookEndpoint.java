package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubWebhookLimits;
import io.devflow.split.gitci.SplitGitHubWebhookService;
import io.devflow.split.gitci.SplitGitHubWebhookService.WebhookOutcome;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Receives GitHub deliveries that the gateway passes on without a session. The signature over the raw bytes is the
 * only proof of the sender, so nothing is parsed, stored or explained before {@link SplitGitHubWebhookService}
 * has checked it.
 */
final class GitHubWebhookEndpoint {
    static final String PATH = "/api/v1/gitci/webhook/github";
    private static final Logger log = LoggerFactory.getLogger(GitHubWebhookEndpoint.class);
    private static final Pattern SELECTOR = Pattern.compile(
            "repositoryId=([0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12})");
    private static final int MAX_IN_FLIGHT = 16;

    private final SplitGitHubWebhookService service;
    private final boolean publicAddress;
    private final ObjectMapper json;
    private final MeterRegistry meters;
    private final GitHubWebhookLimits limits = new GitHubWebhookLimits();
    private final Semaphore inFlight = new Semaphore(MAX_IN_FLIGHT);

    /** {@code service} is null when this process has no repository key. */
    GitHubWebhookEndpoint(SplitGitHubWebhookService service, String publicBaseUrl, ObjectMapper json,
            MeterRegistry meters) {
        this.service = service;
        this.publicAddress = publicBaseUrl != null && !publicBaseUrl.isBlank();
        this.json = json;
        this.meters = meters;
    }

    /** Without a public address no repository can have a working callback, so the receiver stays closed. */
    boolean available() {
        return service != null && publicAddress;
    }

    /** The caller has verified that the gateway sent this request. The body is in memory and at most 1 MiB. */
    void receive(HttpServletRequest request, HttpServletResponse response) throws IOException {
        WebhookOutcome outcome = answer(request);
        String code = outcome.problemCode();
        meters.counter("devflow.gitci.webhook.requests", "outcome", code == null ? "accepted" : "rejected",
                "code", code == null ? "none" : code).increment();
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setStatus(outcome.httpStatus());
        if (code == null) {
            if (outcome.httpStatus() == 200) {
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                json.writeValue(response.getOutputStream(), Map.of("status", "ok"));
            }
            return;
        }
        if (outcome.httpStatus() == 429 || outcome.httpStatus() == 503) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "5");
        }
        var problem = new LinkedHashMap<String, Object>();
        problem.put("type", "about:blank");
        problem.put("status", outcome.httpStatus());
        problem.put("code", code);
        problem.put("detail", outcome.detail());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem);
    }

    private WebhookOutcome answer(HttpServletRequest request) throws IOException {
        if (!available()) return unavailable();
        if (!limits.allowPeer(SplitRuntimeEndpoints.clientAddress(request))) {
            return WebhookOutcome.error(429, "WEBHOOK_RATE_LIMITED", "Too many webhook requests");
        }
        if (!inFlight.tryAcquire()) return unavailable();
        UUID repository = null;
        try {
            var selector = SELECTOR.matcher(String.valueOf(request.getQueryString()));
            if (!selector.matches()) {
                return WebhookOutcome.error(400, "WEBHOOK_INVALID_SELECTOR", "Exactly one repositoryId is required");
            }
            repository = UUID.fromString(selector.group(1));
            return service.handleWebhook(repository,
                    RequestSignature.single(request, "X-GitHub-Event"),
                    RequestSignature.single(request, "X-GitHub-Delivery"),
                    RequestSignature.single(request, "X-Hub-Signature-256"),
                    request.getContentType(), request.getInputStream().readAllBytes(), Instant.now());
        } catch (SQLException | RuntimeException failed) {
            // Rolled back. GitHub shows the delivery as failed, and it can be sent again under the same ID.
            log.warn("GitHub webhook unavailable repositoryId={} exceptionType={}", repository,
                    failed.getClass().getSimpleName());
            return unavailable();
        } finally {
            inFlight.release();
        }
    }

    private static WebhookOutcome unavailable() {
        return WebhookOutcome.error(503, "WEBHOOK_UNAVAILABLE", "Webhook processing is temporarily unavailable");
    }
}
