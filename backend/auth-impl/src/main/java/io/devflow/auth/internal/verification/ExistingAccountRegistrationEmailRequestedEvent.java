package io.devflow.auth.internal.verification;

import io.devflow.auth.internal.support.EmailLanguage;
import java.util.UUID;

/**
 * Module-internal event asking for an "account already exists" email once the transaction commits.
 * Not a {@code DevFlowEvent}: it never leaves the auth module and carries no token.
 *
 * <p>Overrides {@link #toString()} to keep the recipient email out of logs.
 */
public record ExistingAccountRegistrationEmailRequestedEvent(
        UUID userId,
        String email,
        String fullName,
        EmailLanguage language
) {

    @Override
    public String toString() {
        return "ExistingAccountRegistrationEmailRequestedEvent[userId=" + userId + "]";
    }
}
