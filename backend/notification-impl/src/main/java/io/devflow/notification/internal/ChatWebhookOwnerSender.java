package io.devflow.notification.internal;

import io.devflow.notification.internal.ChatWebhookDeliveryStore.Claim;
import java.time.Duration;
import java.util.Set;

/** Asks Auth and Board again right before a queued message leaves, and records that it is about to leave. */
class ChatWebhookOwnerSender extends ChatWebhookDeliverySender {
    private final ChatWebhookOwnerStore store;
    private final NotificationOwnerAnswers owners;
    private final NotificationRestConfiguration.TestMessageBudget testBudget;

    ChatWebhookOwnerSender(ChatWebhookCipher cipher, ChatWebhookHttpClient client,
            ChatWebhookCircuitBreakerRegistry breakers, ChatWebhookOwnerStore store, NotificationOwnerAnswers owners,
            NotificationRestConfiguration.TestMessageBudget testBudget) {
        super(cipher, client, breakers, store);
        this.store = store;
        this.owners = owners;
        this.testBudget = testBudget;
    }

    @Override
    Result deliver(Claim job) {
        try {
            if (!mayStillBePosted(job)) {
                return new Result(Kind.DESTINATION_GONE, null, Duration.ZERO);
            }
        } catch (NotificationOwnerAnswers.Unavailable outage) {
            // Says nothing about this message or its receiver.
            return new Result(Kind.OWNER_UNAVAILABLE, null, Duration.ZERO);
        }
        if (!store.markPosting(job)) {
            // Another worker has taken over. It decides, and the outcome of this attempt is not recorded.
            return new Result(Kind.TRANSIENT, null, Duration.ZERO);
        }
        // Reads the webhook after the answers above, so a webhook that was just deleted or disabled gets nothing.
        return super.deliver(job);
    }

    private boolean mayStillBePosted(Claim job) {
        var task = store.task(job).orElse(null);
        if (task == null) {
            return false;
        }
        var now = owners.withDeadline();
        return now.workspaceExists(job.workspaceId())
                && now.activeTaskBoards(job.workspaceId(), Set.of(task)).containsKey(task);
    }

    @Override
    Duration testLimit() {
        return testBudget.remaining();
    }
}
