package io.devflow.auth.internal.oauth;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Fails startup when GitHub sign-in is enabled without OAuth App credentials (fail closed, same as Turnstile).
 */
@Component
public class GitHubOAuthStartupCheck {

    private static final Logger log = LoggerFactory.getLogger(GitHubOAuthStartupCheck.class);

    private final GitHubOAuthProperties properties;

    public GitHubOAuthStartupCheck(GitHubOAuthProperties properties) {
        this.properties = properties;
    }

    @PostConstruct
    void validate() {
        if (!properties.isEnabled()) {
            log.info("GitHub sign-in is disabled (devflow.oauth.github.enabled=false)");
            return;
        }
        if (!StringUtils.hasText(properties.getClientId()) || !StringUtils.hasText(properties.getClientSecret())) {
            throw new IllegalStateException("devflow.oauth.github.enabled=true requires "
                    + "devflow.oauth.github.client-id and devflow.oauth.github.client-secret "
                    + "(GITHUB_OAUTH_CLIENT_ID / GITHUB_OAUTH_CLIENT_SECRET)");
        }
    }
}
