package io.devflow.split.contract.auth;

/** Live authorization/verification decision status returned by Auth (design.md §2, §5). */
public enum AuthDecisionStatus {
    ALLOW,
    DENY_INVALID_IDENTITY,
    DENY_FORBIDDEN,
    DENY_REVOKED,
    DENY_LEGACY_SID_REQUIRED,
    DENY_WRONG_TRANSPORT,
    DENY_UNAUTHORIZED_CALLER,
    DENY_REPLAYED_ASSERTION,
    DENY_STALE_DECISION,
    UNAVAILABLE_DEPENDENCY
}
