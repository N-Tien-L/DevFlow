package io.devflow.split.transport;

import io.devflow.split.contract.transport.BrokerPublishStatus;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Relays an owner-local outbox through RabbitMQ using the database's attempt fence. */
public final class RabbitMqOutboxRelayWorker {

    private static final Duration LEASE_DURATION = Duration.ofSeconds(30);
    private static final int MAX_ATTEMPTS = 5;

    private final JdbcSplitTransportStore store;
    private final RabbitMqSplitBroker broker;
    private final Clock clock;
    private final String workerId = UUID.randomUUID().toString();

    public RabbitMqOutboxRelayWorker(JdbcSplitTransportStore store, RabbitMqSplitBroker broker, Clock clock) {
        this.store = store;
        this.broker = broker;
        this.clock = clock;
    }

    /** Returns whether a delivery was claimed. Only one pending delivery is leased per call. */
    public boolean relayOne() throws SQLException {
        var claims = store.claimPendingDeliveryAttempts(workerId, clock.instant(), LEASE_DURATION, null, 1);
        if (claims.isEmpty()) {
            return false;
        }
        var claim = claims.getFirst();
        Instant now = clock.instant();
        if (!now.isBefore(claim.leaseExpiresAt())) {
            return true;
        }
        if (claim.attemptCount() > MAX_ATTEMPTS) {
            store.recordPublishFailure(claim, "PUBLISH_LEASE_EXPIRED_AT_RETRY_LIMIT", now, null);
            return true;
        }

        BrokerPublishStatus outcome = broker.publishMandatory(claim.envelope());
        Instant completedAt = clock.instant();
        if (outcome == BrokerPublishStatus.CONFIRMED) {
            store.markDestinationConfirmed(claim, completedAt);
        } else {
            boolean terminal = outcome == BrokerPublishStatus.ACL_DENIED || claim.attemptCount() == MAX_ATTEMPTS;
            Instant retryAt = terminal ? null : completedAt.plusSeconds(1L << (claim.attemptCount() - 1));
            store.recordPublishFailure(claim, outcome.name(), completedAt, retryAt);
        }
        return true;
    }
}
