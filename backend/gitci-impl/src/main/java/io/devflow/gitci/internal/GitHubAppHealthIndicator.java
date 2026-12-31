package io.devflow.gitci.internal;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/** Reports local configuration on the management port without probing GitHub. */
@Component("githubAppHealthIndicator")
final class GitHubAppHealthIndicator implements HealthIndicator {
    private final GitHubAppOAuthConfig app;
    private final GitHubPullRequestAppProperties signing;
    private final long appId;
    private final boolean draftPublicationEnabled;

    GitHubAppHealthIndicator(GitHubAppOAuthConfig app, GitHubPullRequestAppProperties signing,
                            @Value("${devflow.gitci.github-app.app-id:0}") long appId,
                            @Value("${devflow.gitci.draft-pr.enabled:false}") boolean draftPublicationEnabled) {
        this.app = app;
        this.signing = signing;
        this.appId = appId;
        this.draftPublicationEnabled = draftPublicationEnabled;
    }

    @Override
    public Health health() {
        if (!app.enabled) {
            return report(draftPublicationEnabled ? Health.down() : Health.up(), "disabled");
        }
        if (!signing.isEnabled() || !Long.toString(appId).equals(signing.getAppId())) {
            return report(Health.down(), "signing-unavailable");
        }
        return report(Health.up(), "configured");
    }

    private Health report(Health.Builder health, String mode) {
        return health.withDetail("mode", mode)
                .withDetail("draftPublicationEnabled", draftPublicationEnabled)
                .build();
    }
}
