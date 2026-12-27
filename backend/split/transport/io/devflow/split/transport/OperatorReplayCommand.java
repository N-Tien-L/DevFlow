package io.devflow.split.transport;

import io.devflow.split.contract.transport.ReplayAuthorization;
import io.devflow.split.contract.transport.ReplayResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;

/**
 * Offline operator replay of one quarantined event (design.md §4.5). Run as a one-shot process; it
 * opens no listener. Both the provisioned and the presented token are read from files.
 *
 * <p>Arguments: {@code replay --event-id ID --operator NAME --reason TEXT --token-file PATH}.
 */
public final class OperatorReplayCommand {

    public static final int EXIT_REPLAYED = 0;
    public static final int EXIT_USAGE = 2;
    public static final int EXIT_REFUSED = 3;

    private OperatorReplayCommand() {
    }

    public static int run(
            String consumer, DataSource data, Path provisionedTokenFile, String[] args,
            Function<JdbcSplitTransportStore, JdbcSplitTransportStore.Redelivery> ownerConsumer)
            throws SQLException, IOException {
        Map<String, String> options = new HashMap<>();
        for (int i = 1; i + 1 < args.length; i += 2) {
            options.put(args[i], args[i + 1]);
        }
        if (args.length != 9 || !options.keySet().equals(
                java.util.Set.of("--event-id", "--operator", "--reason", "--token-file"))) {
            System.out.println("usage: replay --event-id ID --operator NAME --reason TEXT --token-file PATH");
            return EXIT_USAGE;
        }
        UUID eventId = UUID.fromString(options.get("--event-id"));
        var store = new JdbcSplitTransportStore(data,
                provisionedTokenFile == null ? null : Files.readString(provisionedTokenFile).strip());
        Instant now = Instant.now();
        var auth = new ReplayAuthorization(options.get("--operator"),
                Files.readString(Path.of(options.get("--token-file"))).strip(),
                options.get("--reason"), UUID.randomUUID(), now);
        ReplayResult result = store.replayThrough(consumer, eventId, auth, now, ownerConsumer.apply(store));
        System.out.println("REPLAY consumer=" + consumer + " eventId=" + eventId
                + " status=" + result.httpStatus() + " code=" + result.reason());
        return result.replayed() ? EXIT_REPLAYED : EXIT_REFUSED;
    }
}
