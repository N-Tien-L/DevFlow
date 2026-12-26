package io.devflow.split.contract.route;

import java.util.Locale;

/** Authoritative service owners in the five-service split topology. */
public enum ServiceOwner {
    AI("ai"),
    AUTH("auth"),
    BOARD("board"),
    GITCI("gitci"),
    NOTIFICATION("notification");

    private final String wireName;

    ServiceOwner(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static ServiceOwner fromWireName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Service owner must not be blank");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        for (ServiceOwner owner : values()) {
            if (owner.wireName.equals(normalized)) {
                return owner;
            }
        }
        throw new IllegalArgumentException("Unknown service owner: " + raw);
    }
}
