package io.devflow.auth.internal.oauth;

/**
 * A GitHub OAuth callback that ends without signing in, linking or re-authenticating. Carries the error code the
 * SPA receives as {@code ?error=<code>} and the metric outcome. The message is safe to log: it never contains a
 * code, state, token or email.
 */
public class OAuthFailure extends RuntimeException {

    public static final String STATE_INVALID = "OAUTH_STATE_INVALID";
    public static final String CANCELLED = "OAUTH_CANCELLED";
    public static final String PROVIDER_UNAVAILABLE = "OAUTH_PROVIDER_UNAVAILABLE";
    public static final String EMAIL_UNVERIFIED = "GITHUB_EMAIL_UNVERIFIED";
    public static final String EMAIL_DOMAIN_REJECTED = "EMAIL_DOMAIN_REJECTED";
    public static final String LINK_REQUIRED = "GITHUB_ACCOUNT_LINK_REQUIRED";
    public static final String IDENTITY_IN_USE = "GITHUB_IDENTITY_IN_USE";
    public static final String ALREADY_LINKED = "GITHUB_ALREADY_LINKED";
    public static final String REAUTHENTICATION_FAILED = "REAUTHENTICATION_FAILED";

    private final String code;
    private final String outcome;

    public OAuthFailure(String code, String outcome) {
        super(code);
        this.code = code;
        this.outcome = outcome;
    }

    public static OAuthFailure stateInvalid() {
        return new OAuthFailure(STATE_INVALID, "state_invalid");
    }

    public String getCode() {
        return code;
    }

    /** Metric outcome for {@code devflow.auth.oauth}. */
    public String getOutcome() {
        return outcome;
    }
}
