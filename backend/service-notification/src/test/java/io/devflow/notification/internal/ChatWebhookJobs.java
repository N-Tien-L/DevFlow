package io.devflow.notification.internal;

import java.util.UUID;
import org.springframework.context.ApplicationContext;

/** Runs the chat webhook jobs of a started Notification one step at a time. */
public final class ChatWebhookJobs {
    private final ApplicationContext service;

    public ChatWebhookJobs(ApplicationContext service) {
        this.service = service;
    }

    public ChatWebhookQueue queue() {
        return service.getBean(ChatWebhookQueue.class);
    }

    /** Sends one message on this thread. False when none is due. */
    public boolean deliver() {
        return service.getBean(ChatWebhookDeliveryWorker.class).process();
    }

    /** What the timer does. The messages leave on the threads of the service. */
    public void poll() {
        service.getBean(ChatWebhookOwnerJobs.class).deliver();
    }

    public void retain() {
        service.getBean(ChatWebhookCleanup.class).retain();
    }

    public String circuit(UUID webhook) {
        return service.getBean(ChatWebhookCircuitBreakerRegistry.class).state(webhook);
    }

    /** An open circuit lets the next call through after a minute of real time. */
    public void closeCircuit(UUID webhook) {
        service.getBean(ChatWebhookCircuitBreakerRegistry.class).evict(webhook);
    }

    public String encrypt(UUID workspace, UUID webhook, String url) {
        return service.getBean(ChatWebhookCipher.class).encrypt(workspace, webhook, url);
    }

    /** What saving the webhook as disabled, or for another platform, does with its messages. */
    public void cancelQueued(UUID webhook) {
        service.getBean(ChatWebhookOwnerStore.class).cancelQueued(webhook, java.time.Instant.now());
    }

    public static int maxWaiting() {
        return ChatWebhookOwnerStore.MAX_WAITING;
    }
}
