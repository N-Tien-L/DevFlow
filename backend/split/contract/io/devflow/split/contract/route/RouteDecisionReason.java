package io.devflow.split.contract.route;

/** Structured outcome code explaining why a route request was allowed or denied. */
public enum RouteDecisionReason {
    ALLOWED_REQUIRED,
    ALLOWED_OPTIONAL_ENABLED,
    DENIED_CLOSED_ROUTE,
    DENIED_OPTIONAL_CLOSED,
    DENIED_UNCLASSIFIED_ROUTE,
    DENIED_AMBIGUOUS_ENCODING,
    DENIED_METHOD_OVERRIDE,
    DENIED_FORGED_INTERNAL_HEADER,
    DENIED_DIRECT_OWNER_MISMATCH,
    DENIED_WRONG_TRANSPORT_CREDENTIAL
}
