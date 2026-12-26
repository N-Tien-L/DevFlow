package io.devflow.split;

import io.devflow.split.transport.RabbitMqSplitBroker;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

final class BrokerLoop {
    interface Handler { ConsumerDeliveryOutcome accept(SplitEventEnvelope event, Instant now) throws Exception; }
    interface Job { void run(RabbitMqSplitBroker broker) throws Exception; }

    static AutoCloseable consume(String owner, Handler handler) {
        return start(owner, broker -> {
            broker.declareAndBindDestinationQueue(owner);
            boolean retrying = false;
            while (!Thread.currentThread().isInterrupted()) {
                var result = broker.consumeOne(owner, event -> {
                    try { return handler.accept(event, Instant.now()); }
                    catch (Exception failure) { return ConsumerDeliveryOutcome.RETRY_SCHEDULED; }
                });
                if (result == ConsumerDeliveryOutcome.RETRY_SCHEDULED) {
                    if (!retrying) org.slf4j.LoggerFactory.getLogger(BrokerLoop.class)
                            .warn("{} delivery deferred for retry", owner);
                    retrying = true;
                    Thread.sleep(1000);
                } else {
                    if (result == null) Thread.sleep(300);
                    else retrying = false;
                }
            }
        });
    }

    static AutoCloseable start(String name, Job job) {
        var env = System.getenv();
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
                    org.slf4j.LoggerFactory.getLogger(BrokerLoop.class).warn("{} broker unavailable", name);
                    try { Thread.sleep(1500); } catch (InterruptedException stop) { return; }
                }
            }
        });
        return thread::interrupt;
    }
}
