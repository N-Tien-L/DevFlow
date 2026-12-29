package io.devflow.auth.internal.entity;

/**
 * External sign-in provider of a {@link UserIdentityEntity}. Keep in sync with the
 * {@code ck_user_identities_provider} DB check constraint.
 */
public enum IdentityProvider {
    GITHUB
}
