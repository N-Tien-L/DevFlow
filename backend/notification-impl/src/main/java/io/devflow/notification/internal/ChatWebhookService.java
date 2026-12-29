package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.notification.internal.ChatWebhookDeliverySender.Kind;
import io.devflow.notification.internal.ChatWebhookDeliveryStore.Destination;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Workspace chat webhook administration and the admin Test send (T-063 Tasks 2.2/2.3/3.4, design D5/D7).
 *
 * <p>Every entry point runs the D7 role gate first (404 for a non-member, 403 for a {@code MEMBER},
 * 503 when the Auth lookup fails) and then touches only rows matching BOTH {@code workspace_id} and
 * {@code id}. A supplied URL is validated — including DNS admission — <strong>before</strong> the write
 * transaction opens (backend skill: no outbound call inside a transaction), so a rejected replacement
 * leaves the stored credential and its delivery history intact.
 *
 * <p>Disabling a destination cancels its queued work and evicts its breaker so a later re-enable neither
 * replays old alerts nor inherits an open breaker (spec "Disabled destination").
 */
@Service
class ChatWebhookService {
    private static final int LABEL_MAX = 80;
    private static final int URL_MAX = ChatWebhookUrlValidator.MAX_LENGTH;

    private final ChatWebhookStore store;
    private final ChatWebhookCipher cipher;
    private final ChatWebhookUrlValidator validator;
    private final NotificationWebhookProperties properties;
    private final AuthApi auth;
    private final ChatWebhookBreakerStateReader breaker;
    private final TransactionOperations transactions;
    private final ChatWebhookDeliveryStore deliveries;
    private final ChatWebhookDeliverySender sender;
    private final ChatWebhookRenderer renderer;
    private final ChatWebhookMetrics metrics;
    private final NotificationWorkspaceWriteFence writeFence;

    ChatWebhookService(ChatWebhookStore store, ChatWebhookCipher cipher, ChatWebhookUrlValidator validator,
            NotificationWebhookProperties properties, AuthApi auth, ChatWebhookBreakerStateReader breaker,
            TransactionOperations transactions, ChatWebhookDeliveryStore deliveries, ChatWebhookDeliverySender sender,
            ChatWebhookRenderer renderer, ChatWebhookMetrics metrics) {
        this(store, cipher, validator, properties, auth, breaker, transactions, deliveries, sender, renderer, metrics,
                NotificationWorkspaceWriteFence.legacyBackwardCompatible());
    }

    @org.springframework.beans.factory.annotation.Autowired
    ChatWebhookService(ChatWebhookStore store, ChatWebhookCipher cipher, ChatWebhookUrlValidator validator,
            NotificationWebhookProperties properties, AuthApi auth, ChatWebhookBreakerStateReader breaker,
            TransactionOperations transactions, ChatWebhookDeliveryStore deliveries, ChatWebhookDeliverySender sender,
            ChatWebhookRenderer renderer, ChatWebhookMetrics metrics, NotificationWorkspaceWriteFence writeFence) {
        this.store = store;
        this.cipher = cipher;
        this.validator = validator;
        this.properties = properties;
        this.auth = auth;
        this.breaker = breaker;
        this.transactions = transactions;
        this.deliveries = deliveries;
        this.sender = sender;
        this.renderer = renderer;
        this.metrics = metrics;
        this.writeFence = writeFence;
    }

    /** One validated, normalized request; {@code url} is null unless the client supplied a usable one. */
    record Command(String label, ChatWebhookPlatform platform, String url, boolean urlSupplied,
            Set<ChatWebhookEventFamily> events, boolean enabled) {
    }

    /** Roles are asked before the transaction, because split Notification asks Auth over the network. */
    List<ChatWebhookDestinationResponse> list(UUID actorId, UUID workspaceId) {
        requireManager(actorId, workspaceId);
        return transactions.execute(status -> store.list(workspaceId)).stream()
                .map(destination -> ChatWebhookDestinationResponse.of(destination, breaker))
                .toList();
    }

    ChatWebhookDestinationResponse create(UUID actorId, UUID workspaceId,
            ChatWebhookDestinationResponse.UpsertRequest request) {
        requireManager(actorId, workspaceId);
        Command command = validate(request, true);
        if (!cipher.available()) {
            metrics.admissionRejected("secret_unavailable");
            throw unavailable();
        }
        // Admission (allow-list + DNS) runs before any transaction opens.
        ChatWebhookUrlValidator.Target target;
        try {
            target = validator.validate(command.platform(), command.url());
        } catch (ChatWebhookException exception) {
            metrics.admissionRejected("target_blocked");
            throw exception;
        }
        UUID webhookId = java.util.UUID.randomUUID();
        String ciphertext = cipher.encrypt(workspaceId, webhookId, command.url());
        // The name lookup can take seconds, and the role may be gone since.
        requireManager(actorId, workspaceId);
        return transactions.execute(status -> {
            writeFence.require(workspaceId);
            if (store.count(workspaceId) >= ChatWebhookStore.MAX_DESTINATIONS) {
                throw invalid(Map.of("label", "This workspace already has the maximum of "
                        + ChatWebhookStore.MAX_DESTINATIONS + " destinations."));
            }
            if (store.labelTaken(workspaceId, command.label(), null)) {
                throw duplicateLabel();
            }
            store.insert(webhookId, workspaceId, command.label(), command.platform(), ciphertext,
                    target.maskedUrl(), target.host(), properties.getCurrentKeyVersion(), command.enabled(),
                    actorId, List.copyOf(command.events()));
            return response(workspaceId, webhookId);
        });
    }

    ChatWebhookDestinationResponse update(UUID actorId, UUID workspaceId, UUID webhookId,
            ChatWebhookDestinationResponse.UpsertRequest request) {
        requireManager(actorId, workspaceId);
        Command command = validate(request, false);
        ChatWebhookStore.Credential stored = store.findCredential(workspaceId, webhookId)
                .orElseThrow(ChatWebhookService::webhookNotFound);

        if (command.urlSupplied()) {
            // Replacing the credential: full admission first, outside the transaction.
            if (!cipher.available()) {
                metrics.admissionRejected("secret_unavailable");
                throw unavailable();
            }
            ChatWebhookUrlValidator.Target target;
            try {
                target = validator.validate(command.platform(), command.url());
            } catch (ChatWebhookException exception) {
                metrics.admissionRejected("target_blocked");
                throw exception;
            }
            String ciphertext = cipher.encrypt(workspaceId, webhookId, command.url());
            requireManager(actorId, workspaceId);
            ChatWebhookDestinationResponse updated = transactions.execute(status -> {
                writeFence.require(workspaceId);
                if (store.labelTaken(workspaceId, command.label(), webhookId)) {
                    throw duplicateLabel();
                }
                store.updateCredential(workspaceId, webhookId, command.label(), command.platform(), ciphertext,
                        target.maskedUrl(), target.host(), properties.getCurrentKeyVersion(), command.enabled(),
                        List.copyOf(command.events()));
                cancelQueuedWork(webhookId, command, stored.platform());
                return response(workspaceId, webhookId);
            });
            forgetBreaker(webhookId, command.enabled());
            return updated;
        }

        if (command.platform() != stored.platform()) {
            // Metadata-only change that moves the destination to another provider: the stored URL must
            // satisfy the new platform's configured host rule. No new ciphertext is written.
            String url = cipher.available() ? cipher.decrypt(workspaceId, webhookId, stored.ciphertext()) : null;
            if (url == null) {
                metrics.admissionRejected("secret_unavailable");
                throw unavailable();
            }
            try {
                validator.validateShape(command.platform(), url);
            } catch (ChatWebhookException exception) {
                metrics.admissionRejected("target_blocked");
                throw exception;
            }
        }
        ChatWebhookDestinationResponse updated = transactions.execute(status -> {
            writeFence.require(workspaceId);
            if (store.labelTaken(workspaceId, command.label(), webhookId)) {
                throw duplicateLabel();
            }
            store.updateMetadata(workspaceId, webhookId, command.label(), command.platform(), command.enabled(),
                    List.copyOf(command.events()));
            cancelQueuedWork(webhookId, command, stored.platform());
            return response(workspaceId, webhookId);
        });
        forgetBreaker(webhookId, command.enabled());
        return updated;
    }

    void delete(UUID actorId, UUID workspaceId, UUID webhookId) {
        requireManager(actorId, workspaceId);
        transactions.executeWithoutResult(status -> {
            writeFence.require(workspaceId);
            if (!store.delete(workspaceId, webhookId)) {
                throw webhookNotFound();
            }
        });
    }

    /** Evicts the cached breaker after the row is gone, so a re-created id starts closed (Task 4.3). */
    void evictBreaker(UUID webhookId) {
        sender.evict(webhookId);
    }

    /**
     * Task 3.4/4.1: sends one clearly marked sample through the same renderer and pinned transport, with
     * the per-destination breaker. Works for enabled and disabled destinations; decrypts outside every
     * transaction and always reports the attempt instead of failing the request.
     */
    ChatWebhookTestResponse test(UUID actorId, UUID workspaceId, UUID webhookId) {
        requireManager(actorId, workspaceId);
        ChatWebhookStore.Credential stored = store.findCredential(workspaceId, webhookId)
                .orElseThrow(ChatWebhookService::webhookNotFound);
        if (!cipher.available()) {
            metrics.admissionRejected("secret_unavailable");
            throw unavailable();
        }
        Destination credential = new Destination(stored.id(), workspaceId, stored.platform(), stored.ciphertext(),
                stored.keyVersion(), stored.enabled());
        ChatWebhookEventFamily family = stored.events().isEmpty()
                ? ChatWebhookEventFamily.CI_FAILURE : stored.events().getFirst();
        String payload = renderer.renderTest(stored.platform(),
                new ChatWebhookMessage(family, workspaceName(actorId, workspaceId), null, null, null, null, null,
                        null));
        ChatWebhookDeliverySender.Result result;
        try {
            result = sender.test(credential, payload);
        } catch (RuntimeException exception) {
            // The transport is never allowed to surface as an unhandled 500 (spec "Test message").
            result = new ChatWebhookDeliverySender.Result(Kind.TRANSIENT,
                    new ChatWebhookHttpClient.Outcome(0, ChatWebhookHttpClient.NETWORK_FAILED, false, null),
                    java.time.Duration.ZERO);
        }
        if (result == null) {
            result = new ChatWebhookDeliverySender.Result(Kind.TRANSIENT, null, java.time.Duration.ZERO);
        }
        String outcome = testOutcome(result);
        int httpStatus = result.outcome() == null ? 0 : result.outcome().status();
        boolean success = result.kind() == Kind.SENT;
        metrics.delivery(stored.platform().name(), "test", workerOutcome(result.kind()));
        metrics.latency(stored.platform().name(), workerOutcome(result.kind()), result.elapsed());
        return new ChatWebhookTestResponse(success, outcome, httpStatus, breaker.state(webhookId));
    }

    /** The Test response label: the transport decision when known, else the worker label. */
    private static String testOutcome(ChatWebhookDeliverySender.Result result) {
        if (result.kind() == Kind.BREAKER_OPEN) {
            return "breaker_open";
        }
        if (result.outcome() != null) {
            return result.outcome().outcome();
        }
        return ChatWebhookDeliverySender.outcome(result.kind());
    }

    private static String workerOutcome(Kind kind) {
        return ChatWebhookDeliverySender.outcome(kind);
    }

    /** The caller's workspace name, used as message context; never a credential or an email. */
    private String workspaceName(UUID actorId, UUID workspaceId) {
        try {
            List<WorkspaceSummary> memberships = auth.findWorkspacesForUser(actorId);
            if (memberships != null) {
                return memberships.stream().filter(item -> workspaceId.equals(item.id()))
                        .map(WorkspaceSummary::name).findFirst().orElse("Workspace");
            }
        } catch (RuntimeException exception) {
            // The name is cosmetic; the test must still run.
        }
        return "Workspace";
    }

    /**
     * Task 4.1: a disable cancels queued work in the same transaction; enabling replays nothing. So does a move to
     * another platform, because queued messages are already rendered for the old one. A new URL on the same platform
     * is a rotated secret (design D5) and keeps the queue.
     */
    private void cancelQueuedWork(UUID webhookId, Command command, ChatWebhookPlatform previous) {
        if (!command.enabled() || command.platform() != previous) {
            deliveries.cancelQueued(webhookId, java.time.Instant.now());
        }
    }

    private void forgetBreaker(UUID webhookId, boolean enabled) {
        if (!enabled) {
            sender.evict(webhookId);
        }
    }

    // --- D7 role gate ---------------------------------------------------------

    /** Mirrors {@code BoardCustomFieldService.requireAdminOrOwner}: fail closed on any lookup failure. */
    private void requireManager(UUID actorId, UUID workspaceId) {
        if (actorId == null) {
            throw new NotificationException(401, "AUTHENTICATION_REQUIRED", "Authentication required.");
        }
        List<WorkspaceSummary> memberships;
        try {
            memberships = auth.findWorkspacesForUser(actorId);
        } catch (NotificationException decided) {
            // Split Notification: a revoked session, or an Auth that gave no answer.
            throw decided;
        } catch (RuntimeException exception) {
            // Never chain: a cross-module failure must not leak its message into the response.
            throw new NotificationException(503, null, "Notification dependencies are unavailable.", 5L);
        }
        if (memberships == null) {
            throw new NotificationException(503, null, "Notification dependencies are unavailable.", 5L);
        }
        WorkspaceSummary membership = memberships.stream()
                .filter(item -> workspaceId.equals(item.id()))
                .findFirst()
                .orElseThrow(() -> new NotificationException(404, "WORKSPACE_NOT_FOUND", "Workspace not found."));
        if (!"ADMIN".equals(membership.role()) && !"OWNER".equals(membership.role())) {
            throw new NotificationException(403, "WORKSPACE_ADMIN_REQUIRED",
                    "Only workspace owners and administrators can manage chat webhooks.");
        }
    }

    // --- validation -----------------------------------------------------------

    private Command validate(ChatWebhookDestinationResponse.UpsertRequest request, boolean create) {
        Map<String, String> errors = new LinkedHashMap<>();
        String label = request.label() == null ? "" : request.label().trim();
        if (label.isEmpty() || label.length() > LABEL_MAX) {
            errors.put("label", "Use a label of 1 to " + LABEL_MAX + " characters.");
        }
        ChatWebhookPlatform platform = ChatWebhookPlatform.of(request.platform()).orElse(null);
        if (platform == null) {
            errors.put("platform", "Choose SLACK, DISCORD or TEAMS.");
        }
        Set<ChatWebhookEventFamily> events = EnumSet.noneOf(ChatWebhookEventFamily.class);
        if (request.events() == null || request.events().isEmpty()) {
            errors.put("events", "Choose at least one event family.");
        } else {
            for (String value : request.events()) {
                ChatWebhookEventFamily.of(value).ifPresentOrElse(events::add,
                        () -> errors.putIfAbsent("events", "Choose at least one event family."));
            }
        }
        String url = request.url() == null ? null : request.url().trim();
        boolean urlSupplied = url != null && !url.isEmpty();
        if (create && !urlSupplied) {
            errors.put("url", "Provide a valid HTTPS webhook URL.");
        }
        if (urlSupplied && url.length() > URL_MAX) {
            errors.put("url", "Provide a valid HTTPS webhook URL.");
        }
        if (!errors.isEmpty()) {
            metrics.admissionRejected("invalid_request");
            throw invalid(errors);
        }
        return new Command(label, platform, urlSupplied ? url : null, urlSupplied,
                EnumSet.copyOf(events), request.enabled() == null || request.enabled());
    }

    private ChatWebhookDestinationResponse response(UUID workspaceId, UUID webhookId) {
        return store.find(workspaceId, webhookId)
                .map(destination -> ChatWebhookDestinationResponse.of(destination, breaker))
                .orElseThrow(ChatWebhookService::webhookNotFound);
    }

    private static ChatWebhookException invalid(Map<String, String> errors) {
        return new ChatWebhookException(400, ChatWebhookException.INVALID_REQUEST,
                "Invalid chat webhook request.", errors);
    }

    private static ChatWebhookException duplicateLabel() {
        return invalid(Map.of("label", "A destination with this label already exists in this workspace."));
    }

    private static ChatWebhookException webhookNotFound() {
        return new ChatWebhookException(404, "WEBHOOK_NOT_FOUND", "Chat webhook destination not found.");
    }

    private static ChatWebhookException unavailable() {
        return new ChatWebhookException(503, ChatWebhookException.SECRET_UNAVAILABLE,
                "Webhook URL storage is unavailable.");
    }
}
