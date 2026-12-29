package io.devflow.auth.internal.support;

import java.util.Comparator;
import java.util.UUID;

/** Unsigned 128-bit UUID ordering identical to PostgreSQL 17 and H2 UUID comparison (T-064). */
public final class UuidOrder {

    public static final Comparator<UUID> COMPARATOR = UuidOrder::compareUnsigned;

    private UuidOrder() {
    }

    public static int compareUnsigned(UUID left, UUID right) {
        int msb = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
        if (msb != 0) {
            return msb;
        }
        return Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
    }
}
