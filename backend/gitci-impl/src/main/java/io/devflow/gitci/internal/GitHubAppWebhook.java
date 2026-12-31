package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubWebhookService.AppOutcome.IGNORED;
import static io.devflow.gitci.internal.GitHubWebhookService.AppOutcome.PING;
import static io.devflow.gitci.internal.GitHubWebhookService.digest;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.gitci.internal.GitHubWebhookService.AppOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/** Authenticates App deliveries before handing signed identities to Git/CI or lifecycle processing. */
@Service
class GitHubAppWebhook {
    private static final Logger log = LoggerFactory.getLogger(GitHubAppWebhook.class);

    private final GitHubWebhookService ingestion;
    private final GitHubAppWebhookLifecycle lifecycle;
    private final GitHubWebhookSignatureVerifier verifier = new GitHubWebhookSignatureVerifier(Clock.systemUTC());
    private final GitHubAppOAuthConfig config;
    private final long appId;
    private final String secret;
    private final Counter signatureRejections;

    GitHubAppWebhook(GitHubWebhookService ingestion, GitHubAppWebhookLifecycle lifecycle, GitHubAppOAuthConfig config,
                     MeterRegistry metrics,
                     @Value("${devflow.gitci.github-app.app-id:0}") long appId,
                     @Value("${devflow.gitci.github-app.webhook-secret:}") String secret) {
        this.ingestion = ingestion;
        this.lifecycle = lifecycle;
        this.config = config;
        this.appId = appId;
        this.secret = secret;
        this.signatureRejections = metrics.counter("devflow.gitci.app.webhook.signature.rejections");
    }

    boolean enabled() {
        return config.enabled;
    }

    AppOutcome receive(String signature, String delivery, String event, byte[] body, boolean hasQuery) {
        if (!verifier.verify(body, signature, secret, null, null)) {
            signatureRejections.increment();
            throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
        }
        if (hasQuery) throw new WebhookFailure(400, "WEBHOOK_INVALID_SELECTOR");
        if (!delivery.matches("[A-Za-z0-9-]{1,128}") || !event.matches("[a-z0-9_]{1,64}"))
            throw new WebhookFailure(400, "WEBHOOK_INVALID_HEADER");
        JsonNode root = ingestion.parse(body);
        try {
            return switch (event) {
                case "ping" -> ping(root);
                case "push", "pull_request", "workflow_run" ->
                        repositoryEvent(event, root, delivery, body);
                case "installation", "installation_repositories" ->
                        lifecycle.receive(event, root, installation(root, true), delivery, digest(body));
                default -> IGNORED;
            };
        } catch (WorkspaceWriteDeniedException | TransactionException | DataAccessException ex) {
            throw new WebhookFailure(503, "WEBHOOK_UNAVAILABLE");
        }
    }

    private static AppOutcome ping(JsonNode root) {
        if (!root.path("zen").isTextual()) throw invalid();
        positive(root.path("hook_id"));
        return PING;
    }

    private AppOutcome repositoryEvent(String event, JsonNode root, String delivery, byte[] body) {
        long installation = installation(root, false);
        long remote = positive(root.path("repository").path("id"));
        if ("push".equals(event)) {
            if (!root.path("ref").isTextual() || !root.path("commits").isArray() || !root.path("after").isTextual())
                throw invalid();
        } else {
            action(root);
            if (!root.path(event).isObject()) throw invalid();
        }
        return ingestion.ingestApp(installation, remote, delivery, digest(body), event, root);
    }

    private long installation(JsonNode root, boolean full) {
        JsonNode installation = root.path("installation");
        if ((full || installation.has("app_id")) && positive(installation.path("app_id")) != appId)
            throw new WebhookFailure(401, "WEBHOOK_UNAUTHORIZED");
        return positive(installation.path("id"));
    }

    static String action(JsonNode root) {
        JsonNode action = root.path("action");
        if (!action.isTextual() || !action.textValue().matches("[a-z0-9_]{1,64}")) throw invalid();
        return action.textValue();
    }

    static long positive(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() <= 0) throw invalid();
        return node.longValue();
    }

    static WebhookFailure invalid() {
        return new WebhookFailure(400, "WEBHOOK_INVALID_PAYLOAD");
    }

    void logRejection() {
        log.warn("GitHub App webhook authentication rejected");
    }
}
