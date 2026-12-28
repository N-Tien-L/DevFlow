package io.devflow.notification.internal;

import io.devflow.notification.internal.NotificationEmailStore.Intent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Gets what a decision needs from Auth and Board before the decision opens its transaction. */
interface NotificationPreflight {

    /** @param pages the page of items after the given one, or the first page for null */
    record Need(UUID user, Function<Intent, List<Intent>> pages) {}

    /** The monolith asks its own modules inside the transaction, so it has nothing to prepare. */
    NotificationPreflight IN_PROCESS = new NotificationPreflight() {
        @Override
        public <T> T decide(Supplier<Optional<Need>> need, Supplier<T> decision) {
            return decision.get();
        }

        @Override
        public boolean covers(UUID user) {
            return true;
        }
    };

    <T> T decide(Supplier<Optional<Need>> need, Supplier<T> decision);

    /** Whether the running decision may decide about this user. */
    boolean covers(UUID user);
}
