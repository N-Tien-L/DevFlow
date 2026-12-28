package io.devflow.split.ai;

import io.devflow.split.transport.OperatorReplayCommand;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Offline replay of a quarantined AI event. A failed CI run only queues the durable job; the running service
 * calls the provider later. Replay the events of one task in their sequence order.
 */
public final class AiOfflineReplayCommand {

    private AiOfflineReplayCommand() {
    }

    public static int run(DataSource data, Path provisionedTokenFile, String[] args)
            throws SQLException, IOException {
        return OperatorReplayCommand.run("ai", data, provisionedTokenFile, args,
                store -> new AiCiSummaryJobs(data, store, signal -> Optional.empty(), null,
                        Clock.systemUTC(), Duration.ofSeconds(15))::consume);
    }
}
