package io.devflow.split;

import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqSplitBroker;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Locale;

final class BrokerLoop {
    interface Handler { ConsumerDeliveryOutcome accept(SplitEventEnvelope event, Instant now) throws Exception; }
    interface Job { void run(RabbitMqSplitBroker broker) throws Exception; }

    static AutoCloseable consume(String owner, MeterRegistry meters, JdbcSplitTransportStore store, Handler handler) {
        return start(owner, meters, broker -> {
            broker.declareAndBindDestinationQueue(owner);
            long retryDelayMs = 1000;
            while (!Thread.currentThread().isInterrupted()) {
                var result = broker.consumeOne(owner, event -> deliver(owner, store, handler, event));
                if (result == null) {
                    Thread.sleep(300);
                    continue;
                }
                meters.counter("devflow.split.delivery", "outcome", result.name().toLowerCase(Locale.ROOT)).increment();
                if (result == ConsumerDeliveryOutcome.RETRY_SCHEDULED) {
                    if (retryDelayMs == 1000) org.slf4j.LoggerFactory.getLogger(BrokerLoop.class)
                            .warn("{} delivery deferred for retry", owner);
                    Thread.sleep(retryDelayMs);
                    retryDelayMs = Math.min(retryDelayMs * 2, 8000);
                } else {
                    if (result == ConsumerDeliveryOutcome.QUARANTINED) {
                        org.slf4j.LoggerFactory.getLogger(BrokerLoop.class).warn("{} delivery quarantined", owner);
                    }
                    retryDelayMs = 1000;
                }
            }
        });
    }

    static ConsumerDeliveryOutcome deliver(
            String owner, JdbcSplitTransportStore store, Handler handler, SplitEventEnvelope event) {
        try {
            if (store.hasPendingQuarantine(owner, event.eventId())) {
                return ConsumerDeliveryOutcome.QUARANTINED;
            }
            if (store.isErased(event.workspaceId())) return ConsumerDeliveryOutcome.STALE_SUPPRESSED;
            Instant now = Instant.now();
            ConsumerDeliveryOutcome outcome;
            try {
                outcome = handler.accept(event, now);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK;
            } catch (Exception failed) {
                outcome = ConsumerDeliveryOutcome.RETRY_SCHEDULED;
            }
            if (outcome == ConsumerDeliveryOutcome.RETRY_SCHEDULED) {
                // A shutdown says nothing about the event, so it must not use up one of its attempts.
                if (Thread.currentThread().isInterrupted()) return ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK;
                return store.recordConsumerFailure(owner, event, now);
            }
            if (outcome != null && outcome != ConsumerDeliveryOutcome.CRASHED_BEFORE_ACK) {
                store.clearConsumerRetry(owner, event.eventId());
            }
            return outcome;
        } catch (SQLException unavailable) {
            // Keep the message in RabbitMQ when retry or quarantine cannot be persisted.
            return ConsumerDeliveryOutcome.RETRY_SCHEDULED;
        }
    }

    static AutoCloseable start(String name, MeterRegistry meters, Job job) {
        var env = System.getenv();
        var reconnects = meters.counter("devflow.split.broker.reconnects");
        var thread = Thread.ofPlatform().daemon(true).name(name + "-broker").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try (var broker = new RabbitMqSplitBroker(env.getOrDefault("SPLIT_BROKER_HOST", "rabbitmq"),
                        Integer.parseInt(env.getOrDefault("SPLIT_BROKER_PORT", "5672")),
                        env.getOrDefault("SPLIT_BROKER_USER", "devflow"),
                        Files.readString(Path.of(env.get("SPLIT_BROKER_PASSWORD_FILE"))).strip(), 4000)) {
                    job.run(broker);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (Exception ex) {
                    reconnects.increment();
                    org.slf4j.LoggerFactory.getLogger(BrokerLoop.class).warn("{} broker unavailable", name);
                    try { Thread.sleep(1500); } catch (InterruptedException stop) { return; }
                }
            }
        });
        return stopping(thread);
    }

    /**
     * Stops a worker before its data source closes. A blocked query ends at the 30 second socket timeout of
     * {@link Database}, so the wait covers it and still fits the 40 second container grace period.
     */
    static AutoCloseable stopping(Thread worker) {
        return () -> {
            worker.interrupt();
            if (!worker.join(java.time.Duration.ofSeconds(32))) {
                org.slf4j.LoggerFactory.getLogger(BrokerLoop.class).warn("{} is still running", worker.getName());
            }
        };
    }
}
