package io.devflow.auth.internal.oauth;

/**
 * GitHub could not be used: timeout, HTTP error, malformed or oversized answer, or the {@code github-oauth}
 * circuit is open. Nothing is created, linked or signed in; the SPA receives {@code OAUTH_PROVIDER_UNAVAILABLE}.
 */
public class OAuthProviderUnavailableException extends OAuthFailure {

    public OAuthProviderUnavailableException() {
        super(PROVIDER_UNAVAILABLE, "provider_unavailable");
    }
}
