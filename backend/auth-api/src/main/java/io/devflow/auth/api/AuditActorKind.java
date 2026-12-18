package io.devflow.auth.api;

/** Actor attribution category for a workspace audit entry (T-064). */
public enum AuditActorKind {
    /** Active or normal user UUID. */
    USER,
    /** Anonymized deleted user ({@code actorId = 00000000-0000-0000-0000-000000000000}). */
    DELETED_USER,
    /** Automated Git/CI transition ({@code actorId = null}). */
    SYSTEM_GIT
}
