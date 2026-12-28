package io.devflow.split.board;

import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqOutboxRelayWorker;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import javax.sql.DataSource;

/** Runs the Board RabbitMQ relay against an already migrated Board runtime database. */
public final class BoardOutboxRelayCli {

    private BoardOutboxRelayCli() {
    }

    public static void run(DataSource dataSource) throws Exception {
        var env = System.getenv();
        String host = env.getOrDefault("SPLIT_BROKER_HOST", "rabbitmq");
        int port = Integer.parseInt(env.getOrDefault("SPLIT_BROKER_PORT", "5672"));
        String username = env.getOrDefault("SPLIT_BROKER_USER", "devflow");
        String password = Files.readString(Path.of(env.getOrDefault(
                "SPLIT_BROKER_PASSWORD_FILE", "/run/secrets/broker_password"))).strip();
        if (password.isBlank()) {
            throw new IllegalArgumentException("Split broker password file is empty");
        }

        var store = new JdbcSplitTransportStore(dataSource, null);
        try (var broker = new RabbitMqSplitBroker(host, port, username, password, 4000)) {
            broker.declareAndBindDestinationQueue("ai");
            broker.declareAndBindDestinationQueue("gitci");
            broker.declareAndBindDestinationQueue("notification");
            var worker = new RabbitMqOutboxRelayWorker(store, broker, Clock.systemUTC());
            while (!Thread.currentThread().isInterrupted()) {
                if (!worker.relayOne()) {
                    Thread.sleep(250);
                }
            }
        }
    }
}
