package io.devflow.split;

import io.devflow.notification.internal.NotificationDelivery;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.notification.NotificationOfflinePreferencesCommand;
import io.devflow.split.notification.NotificationOfflineReplayCommand;
import io.devflow.split.notification.NotificationScopedReadGateway;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Bean;

public final class NotificationApplication {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "fixture".equals(args[0])) {
            runFixture(args);
            return;
        }
        if (args.length > 0 && "replay".equals(args[0])) {
            String token = System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN_FILE");
            int exit;
            try (var data = Database.openRuntimeDataSource("notification", 2)) {
                exit = NotificationOfflineReplayCommand.run(data, scopedGateway(new ScopedReads("notification")),
                        token == null ? null : Path.of(token), args);
            }
            System.exit(exit);
        }
        Database.launch("notification", 3, args, (data, beans) -> {
            registerRest(data, beans);
            String brokerPassFile = System.getenv("SPLIT_BROKER_PASSWORD_FILE");
            // Management closes it after the consumer. It never blocks or fails the caller.
            beans.registerSingleton("realtimeRelay", new RealtimeRelay("notification", Management.meters(beans)));
            if (brokerPassFile != null && !brokerPassFile.isBlank() && Files.isReadable(Path.of(brokerPassFile))) {
                new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(InboxEvents.class);
            }
        });
    }

    /** Starts consuming once the push dispatcher exists. {@link Management} stops it before the pool closes. */
    static class InboxEvents {
        @Bean(destroyMethod = "")
        AutoCloseable inboxEvents(DataSource data, ScopedReads reads, NotificationDelivery delivery,
                RealtimeRelay relay, MeterRegistry meters) {
            var store = new JdbcSplitTransportStore(data, System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN"));
            var consumer = consumer(data, store, scopedGateway(reads), relay, delivery::push);
            return BrokerLoop.consume("notification", meters, store, consumer::consume);
        }
    }

    static NotificationSplitConsumer consumer(DataSource data, JdbcSplitTransportStore store,
            NotificationScopedReadGateway reads, RealtimeRelay relay, NotificationSplitConsumer.AlertPush phone) {
        return new NotificationSplitConsumer(data, store, reads, phone,
                (recipient, stored) -> relay.publish(RealtimeTarget.NOTIFICATIONS, recipient, stored));
    }

    static void registerRest(DataSource data, SingletonBeanRegistry beans) {
        beans.registerSingleton("notificationDataSource", data);
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(NotificationOwnerConfiguration.class);
    }

    static NotificationScopedReadGateway scopedGateway(ScopedReads reads) {
        return new NotificationScopedReadGateway() {
            public boolean isWorkspaceMember(UUID workspace, UUID user) {
                return reads.member(workspace, user);
            }

            public List<UUID> currentOrderedAssigneeIds(UUID workspace, UUID task) {
                return reads.assignees(workspace, task);
            }

            public Optional<UUID> activeBoardId(UUID workspace, UUID task) {
                String board = reads.get("board", "task-context/" + workspace + "/" + task);
                return board.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(board));
            }

            public List<UUID> watcherIds(UUID workspace, UUID task) {
                return reads.get("board", "watchers/" + workspace + "/" + task).lines().map(UUID::fromString).toList();
            }

            public Optional<String> commentExcerpt(UUID workspace, UUID task, UUID comment) {
                String text = reads.get("board", "comment-excerpt/" + workspace + "/" + task + "/" + comment);
                return text.isEmpty() ? Optional.empty() : Optional.of(text);
            }

            public Optional<UUID> userIdByGitHubId(long githubUserId) {
                String user = reads.get("auth", "actor/" + githubUserId);
                return user.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(user));
            }
        };
    }

    private static void runFixture(String[] args) throws Exception {
        String env = argValue(args, "--env", "UNKNOWN");
        String target = argValue(args, "--target", "");
        String version = argValue(args, "--version", "");
        String operator = argValue(args, "--operator", "");
        List<UUID> userIds = Arrays.stream(argValue(args, "--user-ids", "").split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(UUID::fromString)
                .toList();
        String allowlistRaw = System.getenv().getOrDefault("FIXTURE_TARGET_ALLOWLIST", "");
        Set<String> allowlist = allowlistRaw.isBlank() ? Set.of() : Set.of(allowlistRaw.split(","));
        var req = new FixtureRunRequest(
                FixtureEnvironment.valueOf(env), target, allowlist, version,
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, operator, null);
        try (var ds = Database.openRuntimeDataSource("notification", 2)) {
            new NotificationOfflinePreferencesCommand(ds).execute(req, userIds);
            System.out.println("NOTIFICATION_FIXTURE_OK users=" + userIds.size());
        }
    }

    private static String argValue(String[] args, String flag, String fallback) {
        for (int i = 0; i < args.length - 1; i++) {
            if (flag.equals(args[i])) {
                return args[i + 1];
            }
        }
        return fallback;
    }
}
