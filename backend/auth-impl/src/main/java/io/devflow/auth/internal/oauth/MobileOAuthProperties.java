package io.devflow.auth.internal.oauth;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Native mobile GitHub OAuth PKCE S256 settings (M-003). Bound to {@code devflow.oauth.mobile}.
 * Redirect URIs use strict exact matching with no wildcards to prevent open redirects.
 */
@Component
@ConfigurationProperties(prefix = "devflow.oauth.mobile")
public class MobileOAuthProperties {

    private List<String> allowedRedirectUris = new ArrayList<>(List.of("devflow://oauth/github/callback"));

    /**
     * Refuses a mobile LINK unless one of the verified GitHub emails is the account email. Off in the monolith, on in
     * split Auth.
     */
    private boolean linkRequiresAccountEmail = false;

    public boolean isLinkRequiresAccountEmail() {
        return linkRequiresAccountEmail;
    }

    public void setLinkRequiresAccountEmail(boolean linkRequiresAccountEmail) {
        this.linkRequiresAccountEmail = linkRequiresAccountEmail;
    }

    public List<String> getAllowedRedirectUris() {
        return allowedRedirectUris;
    }

    public void setAllowedRedirectUris(List<String> allowedRedirectUris) {
        this.allowedRedirectUris = allowedRedirectUris == null ? new ArrayList<>() : new ArrayList<>(allowedRedirectUris);
    }

    public boolean isAllowedRedirectUri(String redirectUri) {
        if (redirectUri == null || redirectUri.isBlank()) {
            return false;
        }
        for (String allowed : allowedRedirectUris) {
            if (allowed != null && !allowed.isBlank() && allowed.trim().equals(redirectUri)) {
                return true;
            }
        }
        return false;
    }
}
