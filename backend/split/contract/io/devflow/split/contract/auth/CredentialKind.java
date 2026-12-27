package io.devflow.split.contract.auth;

/** Credential class selected by route and transport before inspecting token material. */
public enum CredentialKind {
    ACCESS_JWT,
    REFRESH_JWT,
    PERSONAL_ACCESS_TOKEN,
    NONE,
    UNKNOWN
}
