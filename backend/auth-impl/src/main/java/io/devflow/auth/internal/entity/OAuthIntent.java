package io.devflow.auth.internal.entity;

/**
 * Purpose of an {@link OAuthFlowEntity}; a callback is only honoured for the purpose its flow was started for.
 * Keep in sync with the {@code ck_oauth_flows_intent} DB check constraint.
 */
public enum OAuthIntent {
    /** Sign in or sign up; no DevFlow user yet. */
    LOGIN,
    /** Link a GitHub account to the signed-in user. */
    LINK,
    /** Prove control of the linked GitHub account again before a sensitive action. */
    REAUTH,
    /** Prove the linked GitHub identity for authenticator enrollment only. */
    MFA_ENROLLMENT
}
