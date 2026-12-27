package io.devflow.split.notification;

import io.devflow.split.transport.OperatorReplayCommand;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import javax.sql.DataSource;

/** Offline replay of a quarantined Notification event through the live consumer and its owner reads. */
public final class NotificationOfflineReplayCommand {

    private NotificationOfflineReplayCommand() {
    }

    public static int run(DataSource data, NotificationScopedReadGateway reads, Path provisionedTokenFile,
            String[] args) throws SQLException, IOException {
        return OperatorReplayCommand.run("notification", data, provisionedTokenFile, args,
                store -> new NotificationSplitConsumer(data, store, reads)::consume);
    }
}
