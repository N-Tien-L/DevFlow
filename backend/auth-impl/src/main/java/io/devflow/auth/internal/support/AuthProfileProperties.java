package io.devflow.auth.internal.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Auth profile and mobile Turnstile settings (M-003). Bound to prefix {@code devflow.auth}.
 */
@Component
@ConfigurationProperties(prefix = "devflow.auth")
public class AuthProfileProperties {

    /**
     * Optional mobile WebView hostname accepted alongside {@code FRONTEND_BASE_URL}'s host in Cloudflare
     * Turnstile Siteverify responses. Blank preserves the legacy behavior (no hostname check).
     */
    private String mobileTurnstileHostname = "";

    /**
     * Optional exact HTTPS hostname allowlist for {@code PATCH /api/v1/auth/me} {@code avatarUrl}.
     * Empty allows any syntactically valid {@code https://} URL without userinfo, fragment, or whitespace.
     */
    private List<String> allowedAvatarHosts = new ArrayList<>();

    public String getMobileTurnstileHostname() {
        return mobileTurnstileHostname;
    }

    public void setMobileTurnstileHostname(String mobileTurnstileHostname) {
        this.mobileTurnstileHostname = mobileTurnstileHostname == null ? "" : mobileTurnstileHostname.trim();
    }

    public List<String> getAllowedAvatarHosts() {
        return allowedAvatarHosts;
    }

    public void setAllowedAvatarHosts(List<String> allowedAvatarHosts) {
        this.allowedAvatarHosts = allowedAvatarHosts == null ? new ArrayList<>() : new ArrayList<>(allowedAvatarHosts);
    }

    public boolean isAvatarHostAllowed(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        boolean hasConfigured = false;
        String normalized = host.toLowerCase(Locale.ROOT);
        for (String allowed : allowedAvatarHosts) {
            if (allowed != null && !allowed.isBlank()) {
                hasConfigured = true;
                if (allowed.trim().toLowerCase(Locale.ROOT).equals(normalized)) {
                    return true;
                }
            }
        }
        return !hasConfigured;
    }
}
