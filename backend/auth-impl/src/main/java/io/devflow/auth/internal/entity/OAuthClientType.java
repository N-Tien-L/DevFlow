package io.devflow.auth.internal.entity;

/**
 * Channel that initiated an {@link OAuthFlowEntity}. Keep in sync with {@code ck_oauth_flows_client_type}.
 */
public enum OAuthClientType {
    /** Browser SPA flow protected by HttpOnly binding and handoff cookies. */
    WEB,
    /** Native mobile flow protected by client PKCE S256 and exact deep-link redirect allowlist. */
    MOBILE
}
