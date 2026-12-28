package io.devflow.auth.internal.oauth;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * GitHub sign-in (T-049). Bound to {@code devflow.oauth.github}. Disabled by default, so local runs, CI and tests
 * need no GitHub OAuth App; enabling it without a client id and secret fails startup.
 * The redirect URI is derived from {@code devflow.verification.frontend-base-url}, because {@code /api} is served
 * on the same origin as the SPA in every environment.
 */
@Component
@ConfigurationProperties(prefix = "devflow.oauth.github")
public class GitHubOAuthProperties {

    private boolean enabled = false;

    private boolean restrictedPrebindingOnly = false;

    private String clientId = "";

    /** Never sent to the browser or logged. */
    private String clientSecret = "";

    private String authorizeUrl = "https://github.com/login/oauth/authorize";

    private String tokenUrl = "https://github.com/login/oauth/access_token";

    private String apiBaseUrl = "https://api.github.com";

    private Duration connectTimeout = Duration.ofSeconds(2);

    private Duration readTimeout = Duration.ofSeconds(5);

    /** Lifetime of a started authorization request (state, PKCE verifier, binding cookie). */
    private Duration flowTtl = Duration.ofMinutes(10);

    /** Lifetime of the single-use handoff code the SPA trades for DevFlow JWTs. */
    private Duration handoffTtl = Duration.ofSeconds(60);

    /** Lifetime of the single-use re-authentication grant. */
    private Duration reauthTtl = Duration.ofMinutes(5);

    /**
     * Adds {@code Secure} to the binding cookie. Off only for plain-http local development.
     */
    private boolean secureCookie = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isRestrictedPrebindingOnly() {
        return restrictedPrebindingOnly;
    }

    public void setRestrictedPrebindingOnly(boolean restrictedPrebindingOnly) {
        this.restrictedPrebindingOnly = restrictedPrebindingOnly;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getClientSecret() {
        return clientSecret;
    }

    public void setClientSecret(String clientSecret) {
        this.clientSecret = clientSecret;
    }

    public String getAuthorizeUrl() {
        return authorizeUrl;
    }

    public void setAuthorizeUrl(String authorizeUrl) {
        this.authorizeUrl = authorizeUrl;
    }

    public String getTokenUrl() {
        return tokenUrl;
    }

    public void setTokenUrl(String tokenUrl) {
        this.tokenUrl = tokenUrl;
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    public void setApiBaseUrl(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public Duration getFlowTtl() {
        return flowTtl;
    }

    public void setFlowTtl(Duration flowTtl) {
        this.flowTtl = flowTtl;
    }

    public Duration getHandoffTtl() {
        return handoffTtl;
    }

    public void setHandoffTtl(Duration handoffTtl) {
        this.handoffTtl = handoffTtl;
    }

    public Duration getReauthTtl() {
        return reauthTtl;
    }

    public void setReauthTtl(Duration reauthTtl) {
        this.reauthTtl = reauthTtl;
    }

    public boolean isSecureCookie() {
        return secureCookie;
    }

    public void setSecureCookie(boolean secureCookie) {
        this.secureCookie = secureCookie;
    }
}
