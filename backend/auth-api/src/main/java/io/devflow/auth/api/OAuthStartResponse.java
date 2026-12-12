package io.devflow.auth.api;

/**
 * Response of {@code POST /api/v1/auth/oauth/github/{authorize|link|reauth}}: the GitHub URL the browser must
 * navigate to. The flow's browser-binding cookie is set on the same response.
 */
public record OAuthStartResponse(String authorizationUrl) {

    /** The URL carries the flow's {@code state}; keep it out of logs. */
    @Override
    public String toString() {
        return "OAuthStartResponse[authorizationUrl=***]";
    }
}
