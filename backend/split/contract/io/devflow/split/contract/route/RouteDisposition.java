package io.devflow.split.contract.route;

/** Release disposition for each HTTP route in Appendix D. */
public enum RouteDisposition {
    /** Open only after verification, preserving authentication, roles, limits and scope checks. */
    REQUIRED,
    /** Closed by default until explicitly enabled in a verified release profile. */
    OPTIONAL,
    /** Absent at the gateway and denied by the owning service. */
    CLOSED
}
