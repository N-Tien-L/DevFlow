package io.devflow.auth.api;

/**
 * Which external sign-in providers are enabled ({@code GET /api/v1/auth/providers}, unauthenticated).
 * JSON: {@code {"github": {"enabled": true}}}.
 */
public record AuthProvidersResponse(ProviderStatus github) {

    public record ProviderStatus(boolean enabled) {
    }

    public static AuthProvidersResponse of(boolean githubEnabled) {
        return new AuthProvidersResponse(new ProviderStatus(githubEnabled));
    }
}
