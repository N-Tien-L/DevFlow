package io.devflow.gitci.internal;

import java.util.UUID;

/** The webhook quotas of {@link GitHubWebhookController}, for the split receiver. */
public final class GitHubWebhookLimits {
    private final WebhookQuota peers = new WebhookQuota();
    private final GitHubIntegrationQuota repositories = new GitHubIntegrationQuota();

    /** Before the signature check, so an unknown sender cannot keep the service busy. */
    public boolean allowPeer(String address) {
        return peers.allow(address);
    }

    /** Only for repositories whose signature was valid. */
    public boolean allowRepository(UUID repositoryId) {
        return repositories.allow(repositoryId);
    }
}
