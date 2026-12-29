package io.devflow.gitci.internal;

import jakarta.annotation.PostConstruct;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Deployment settings for the self-serve repository onboarding flow.
 *
 * <p>The callback URL is built only from this externally configured base URL, never from the request
 * {@code Host} header. HTTPS is required except for explicit localhost development.
 */
@Component
@ConfigurationProperties(prefix = "devflow.gitci.repository-onboarding")
public class RepositoryOnboardingProperties {
    /** Fixed by design: the previous webhook secret must stop verifying after exactly this window. */
    static final int REQUIRED_PREVIOUS_SECRET_OVERLAP_HOURS = 24;

    private String publicBaseUrl;
    private int previousSecretOverlapHours = REQUIRED_PREVIOUS_SECRET_OVERLAP_HOURS;

    @PostConstruct
    void validate() {
        if (previousSecretOverlapHours != REQUIRED_PREVIOUS_SECRET_OVERLAP_HOURS) {
            throw new IllegalStateException("devflow.gitci.repository-onboarding.previous-secret-overlap-hours "
                    + "must be exactly " + REQUIRED_PREVIOUS_SECRET_OVERLAP_HOURS);
        }
    }

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String publicBaseUrl) {
        this.publicBaseUrl = publicBaseUrl;
    }

    public int getPreviousSecretOverlapHours() {
        return previousSecretOverlapHours;
    }

    public void setPreviousSecretOverlapHours(int previousSecretOverlapHours) {
        this.previousSecretOverlapHours = previousSecretOverlapHours;
    }

    /** Normalized base URL without a trailing slash, or null when it is absent or unsafe. */
    String validatedBaseUrl() {
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) return null;
        String candidate = publicBaseUrl.trim();
        try {
            URI uri = new URI(candidate);
            if (uri.getScheme() == null || uri.getHost() == null) return null;
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            boolean local = host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1");
            if (!scheme.equals("https") && !(scheme.equals("http") && local)) return null;
            if (uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return null;
            String path = uri.getPath() == null ? "" : uri.getPath();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if (!path.isEmpty() && path.contains("//")) return null;
            return scheme + "://" + uri.getRawAuthority() + path;
        } catch (URISyntaxException ex) {
            return null;
        }
    }
}