package io.devflow.auth.internal.verification;

import io.devflow.auth.internal.support.AuthMailExecutor;
import io.devflow.auth.internal.support.AuthMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Dispatches "account already exists" emails off the request thread after commit on {@link AuthMailExecutor}.
 */
@Component
public class ExistingAccountEmailListener {

    private static final Logger log = LoggerFactory.getLogger(ExistingAccountEmailListener.class);

    private final ExistingAccountEmailSender sender;
    private final AuthMailExecutor executor;
    private final AuthMetrics metrics;

    public ExistingAccountEmailListener(
            ExistingAccountEmailSender sender,
            AuthMailExecutor executor,
            AuthMetrics metrics) {
        this.sender = sender;
        this.executor = executor;
        this.metrics = metrics;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onExistingAccountRegistrationRequested(ExistingAccountRegistrationEmailRequestedEvent event) {
        if (!executor.submit(() -> sender.send(event))) {
            metrics.existingAccountEmail("rejected");
            log.error("Existing-account email task rejected: mail executor saturated");
        }
    }
}
