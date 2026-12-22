package io.devflow.auth.internal.security;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Named token-bucket policies for auth endpoints. Bound to prefix {@code devflow.rate-limit}.
 * Built-in defaults apply unless overridden in configuration.
 */
@Component
@ConfigurationProperties(prefix = "devflow.rate-limit")
public class RateLimitProperties {

    public static final String REFRESH = "refresh";
    public static final String REFRESH_FAMILY = "refresh-family";
    public static final String MFA_CHALLENGE_VERIFY = "mfa-challenge-verify";
    public static final String MFA_SETTINGS = "mfa-settings";
    public static final String MFA_GITHUB = "mfa-github";
    public static final String MFA_ENROLLMENT = "mfa-enrollment";
    public static final String MFA_CONFIRM = "mfa-confirm";
    public static final String MFA_REPLACE = "mfa-replace";
    public static final String SESSION_LIST = "session-list";
    public static final String SESSION_REVOKE = "session-revoke";
    public static final String SESSION_LIST_IP = "session-list-ip";
    public static final String SESSION_REVOKE_IP = "session-revoke-ip";
    public static final String LOGIN = "login";
    public static final String REGISTER = "register";
    public static final String VERIFY_EMAIL = "verify-email";
    public static final String RESEND_VERIFICATION = "resend-verification";
    public static final String RESEND_VERIFICATION_PER_EMAIL = "resend-verification-per-email";
    // Per-user policies for authenticated workspace endpoints (keyed by user id, not IP).
    public static final String WORKSPACE_CREATE = "workspace-create";
    public static final String WORKSPACE_INVITE = "workspace-invite";
    public static final String INVITATION_ACCEPT = "invitation-accept";
    public static final String WORKSPACE_INVITATION_MANAGE = "workspace-invitation-manage";
    public static final String WORKSPACE_MEMBER_MANAGE = "workspace-member-manage";
    // T-064 workspace settings and audit endpoints, per user.
    public static final String WORKSPACE_SETTINGS_READ = "workspace-settings-read";
    public static final String WORKSPACE_SETTINGS_WRITE = "workspace-settings-write";
    public static final String WORKSPACE_DELETE = "workspace-delete";
    public static final String AUDIT_LOG_LIST = "audit-log-list";
    public static final String AUDIT_LOG_EXPORT = "audit-log-export";
    // Personal access tokens (T-038): management per user, MCP usage per token, failed attempts per IP.
    public static final String PAT_CREATE = "pat-create";
    public static final String PAT_MANAGE = "pat-manage";
    public static final String PAT_USE = "pat-use";
    public static final String PAT_AUTH_FAILURE = "pat-auth-failure";
    // Password reset (T-008): per IP on both endpoints, plus per email address on forgot-password.
    public static final String FORGOT_PASSWORD = "forgot-password";
    public static final String FORGOT_PASSWORD_PER_EMAIL = "forgot-password-per-email";
    public static final String RESET_PASSWORD = "reset-password";
    // Account deletion & ownership transfer (T-009), per user. Also caps password guessing via re-authentication.
    public static final String ACCOUNT_DELETE = "account-delete";
    public static final String WORKSPACE_TRANSFER = "workspace-transfer";
    // GitHub sign-in (T-049), per IP: starting a flow (authorize, link, reauth), the callback and the exchange.
    public static final String OAUTH_START = "oauth-start";
    public static final String OAUTH_CALLBACK = "oauth-callback";
    public static final String OAUTH_EXCHANGE = "oauth-exchange";
    // M-003: Profile updates, password changes, logout, session management and invitation previews.
    public static final String PROFILE_UPDATE = "profile-update";
    public static final String CHANGE_PASSWORD = "change-password";
    public static final String LOGOUT = "logout";
    public static final String INVITATION_PREVIEW = "invitation-preview";

    private final Map<String, Policy> policies = new LinkedHashMap<>(Map.ofEntries(
            Map.entry(REFRESH, new Policy(120, Duration.ofMinutes(1))),
            Map.entry(REFRESH_FAMILY, new Policy(12, Duration.ofMinutes(1))),
            Map.entry(MFA_CHALLENGE_VERIFY, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(MFA_SETTINGS, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(MFA_GITHUB, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(MFA_ENROLLMENT, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(MFA_CONFIRM, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(MFA_REPLACE, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(SESSION_LIST, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(SESSION_REVOKE, new Policy(20, Duration.ofMinutes(1))),
            Map.entry(SESSION_LIST_IP, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(SESSION_REVOKE_IP, new Policy(20, Duration.ofMinutes(1))),
            Map.entry(LOGIN, new Policy(5, Duration.ofMinutes(1))),
            Map.entry(REGISTER, new Policy(3, Duration.ofMinutes(10))),
            Map.entry(VERIFY_EMAIL, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(RESEND_VERIFICATION, new Policy(5, Duration.ofHours(1))),
            Map.entry(RESEND_VERIFICATION_PER_EMAIL, new Policy(3, Duration.ofHours(1))),
            Map.entry(WORKSPACE_CREATE, new Policy(5, Duration.ofHours(1))),
            Map.entry(WORKSPACE_INVITE, new Policy(20, Duration.ofHours(1))),
            Map.entry(INVITATION_ACCEPT, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(WORKSPACE_INVITATION_MANAGE, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(WORKSPACE_MEMBER_MANAGE, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(WORKSPACE_SETTINGS_READ, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(WORKSPACE_SETTINGS_WRITE, new Policy(20, Duration.ofMinutes(1))),
            Map.entry(WORKSPACE_DELETE, new Policy(5, Duration.ofMinutes(15))),
            Map.entry(AUDIT_LOG_LIST, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(AUDIT_LOG_EXPORT, new Policy(10, Duration.ofMinutes(10))),
            Map.entry(PAT_CREATE, new Policy(10, Duration.ofHours(1))),
            Map.entry(PAT_MANAGE, new Policy(60, Duration.ofMinutes(1))),
            Map.entry(PAT_USE, new Policy(300, Duration.ofMinutes(1))),
            Map.entry(PAT_AUTH_FAILURE, new Policy(20, Duration.ofMinutes(1))),
            Map.entry(FORGOT_PASSWORD, new Policy(5, Duration.ofMinutes(15))),
            Map.entry(FORGOT_PASSWORD_PER_EMAIL, new Policy(3, Duration.ofHours(1))),
            Map.entry(RESET_PASSWORD, new Policy(10, Duration.ofMinutes(15))),
            Map.entry(ACCOUNT_DELETE, new Policy(5, Duration.ofMinutes(15))),
            Map.entry(WORKSPACE_TRANSFER, new Policy(10, Duration.ofHours(1))),
            Map.entry(OAUTH_START, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(OAUTH_CALLBACK, new Policy(20, Duration.ofMinutes(1))),
            Map.entry(OAUTH_EXCHANGE, new Policy(10, Duration.ofMinutes(1))),
            Map.entry(PROFILE_UPDATE, new Policy(20, Duration.ofMinutes(1))),
            Map.entry(CHANGE_PASSWORD, new Policy(5, Duration.ofMinutes(15))),
            Map.entry(LOGOUT, new Policy(30, Duration.ofMinutes(1))),
            Map.entry(INVITATION_PREVIEW, new Policy(20, Duration.ofMinutes(1)))
    ));

    public Map<String, Policy> getPolicies() {
        return policies;
    }

    public Policy policy(String name) {
        Policy policy = policies.get(name);
        if (policy == null) {
            throw new IllegalArgumentException("Unknown rate limit policy: " + name);
        }
        return policy;
    }

    /**
     * Allows {@code capacity} requests per {@code period} for each client key.
     */
    public static class Policy {

        private long capacity;
        private Duration period;

        public Policy() {
        }

        public Policy(long capacity, Duration period) {
            this.capacity = capacity;
            this.period = period;
        }

        public long getCapacity() {
            return capacity;
        }

        public void setCapacity(long capacity) {
            this.capacity = capacity;
        }

        public Duration getPeriod() {
            return period;
        }

        public void setPeriod(Duration period) {
            this.period = period;
        }
    }
}
