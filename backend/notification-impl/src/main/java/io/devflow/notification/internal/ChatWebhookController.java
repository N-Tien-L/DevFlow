package io.devflow.notification.internal;

import io.devflow.common.security.AuthenticatedActor;
import io.devflow.notification.internal.NotificationRateLimiter.Quota;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Workspace chat webhook administration (T-063 Task 2.2).
 *
 * <p>Routes: {@code GET}/{@code POST /api/v1/workspaces/{workspaceId}/webhooks} and
 * {@code PUT}/{@code DELETE /api/v1/workspaces/{workspaceId}/webhooks/{webhookId}}. Authorization is
 * the D7 role gate inside {@link ChatWebhookService}; this class only resolves the actor and applies
 * the dedicated quota. {@code POST …/{webhookId}/test} arrives with Wave 3 (Task 3.4) and plugs into
 * the same DTO contract through {@link ChatWebhookBreakerStateReader}.
 */
@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/webhooks")
public class ChatWebhookController {
    private final ChatWebhookService service;
    private final NotificationRateLimiter limiter;

    public ChatWebhookController(ChatWebhookService service, NotificationRateLimiter limiter) {
        this.service = service;
        this.limiter = limiter;
    }

    @GetMapping
    public ResponseEntity<List<ChatWebhookDestinationResponse>> list(Authentication authentication,
            @PathVariable UUID workspaceId) {
        UUID actor = actor(authentication, Quota.WEBHOOK_MANAGE);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(actor, workspaceId));
    }

    @PostMapping
    public ResponseEntity<ChatWebhookDestinationResponse> create(Authentication authentication,
            @PathVariable UUID workspaceId, @Valid @RequestBody ChatWebhookDestinationResponse.UpsertRequest request) {
        UUID actor = actor(authentication, Quota.WEBHOOK_MANAGE);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(service.create(actor, workspaceId, request));
    }

    @PutMapping("/{webhookId}")
    public ResponseEntity<ChatWebhookDestinationResponse> update(Authentication authentication,
            @PathVariable UUID workspaceId, @PathVariable UUID webhookId,
            @Valid @RequestBody ChatWebhookDestinationResponse.UpsertRequest request) {
        UUID actor = actor(authentication, Quota.WEBHOOK_MANAGE);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.update(actor, workspaceId, webhookId, request));
    }

    @DeleteMapping("/{webhookId}")
    public ResponseEntity<Void> delete(Authentication authentication, @PathVariable UUID workspaceId,
            @PathVariable UUID webhookId) {
        UUID actor = actor(authentication, Quota.WEBHOOK_MANAGE);
        service.delete(actor, workspaceId, webhookId);
        service.evictBreaker(webhookId);
        return ResponseEntity.noContent().build();
    }

    /**
     * Sends one clearly marked DevFlow sample message (T-063 Task 3.4).
     *
     * <p>Answers 200 with the attempt outcome and the destination's breaker state even when the endpoint
     * fails, times out, redirects or is refused by an open breaker. The response never carries the URL,
     * the host, the path or upstream status text.
     */
    @PostMapping("/{webhookId}/test")
    public ResponseEntity<ChatWebhookTestResponse> test(Authentication authentication, @PathVariable UUID workspaceId,
            @PathVariable UUID webhookId) {
        UUID actor = actor(authentication, Quota.WEBHOOK_TEST);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.test(actor, workspaceId, webhookId));
    }

    private UUID actor(Authentication authentication, Quota quota) {
        UUID actor = NotificationController.authenticatedUser(authentication);
        limiter.check(actor, quota);
        return actor;
    }

}
