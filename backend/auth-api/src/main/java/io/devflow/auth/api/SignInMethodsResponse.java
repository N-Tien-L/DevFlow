package io.devflow.auth.api;

import java.time.Instant;

/**
 * The caller's own sign-in methods ({@code GET /api/v1/auth/me/sign-in-methods}).
 * {@code github} is null when no GitHub account is linked. GitHub emails are never returned.
 */
public record SignInMethodsResponse(boolean hasPassword, GitHubIdentity github) {

    public record GitHubIdentity(String login, Instant linkedAt) {
    }
}
