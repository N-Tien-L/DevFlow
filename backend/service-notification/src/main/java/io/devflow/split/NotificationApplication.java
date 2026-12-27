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
import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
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
            var gateway = scopedGateway(reads);
            var consumer = consumer(data, store, gateway, relay, phone(delivery, gateway));
            return BrokerLoop.consume("notification", meters, store, consumer::consume);
        }
    }

    static NotificationSplitConsumer consumer(DataSource data, JdbcSplitTransportStore store,
            NotificationScopedReadGateway reads, RealtimeRelay relay, NotificationSplitConsumer.AlertPush phone) {
        return new NotificationSplitConsumer(data, store, reads, phone,
                (recipient, stored) -> relay.publish(RealtimeTarget.NOTIFICATIONS, recipient, stored));
    }

    /** Pushes wait in a queue, so Auth confirms the recipient's membership again right before each one is sent. */
    static NotificationSplitConsumer.AlertPush phone(NotificationDelivery delivery, NotificationScopedReadGateway reads) {
        return (type, recipient, board, item) -> delivery.push(type, recipient, board, item,
                () -> reads.currentMembers(item.workspaceId(), Set.of(recipient)).contains(recipient));
    }

    static void registerRest(DataSource data, SingletonBeanRegistry beans) {
        beans.registerSingleton("notificationDataSource", data);
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(NotificationOwnerConfiguration.class);
    }

    static NotificationScopedReadGateway scopedGateway(ScopedReads reads) {
        return new OwnerGateway(reads, null);
    }

    /** @param deadline {@link System#nanoTime()} after which no read may still run, or null for the limit of one read */
    private record OwnerGateway(ScopedReads reads, Long deadline) implements NotificationScopedReadGateway {
        private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);
        /** Auth refuses a longer list. */
        private static final int MEMBERS_PER_READ = 100;

        @Override
        public NotificationScopedReadGateway within(Duration budget) {
            return new OwnerGateway(reads, System.nanoTime() + budget.toNanos());
        }

        @Override
        public Set<UUID> currentMembers(UUID workspace, Collection<UUID> users) {
            var asked = List.copyOf(new LinkedHashSet<>(users));
            var members = new HashSet<UUID>();
            for (int from = 0; from < asked.size(); from += MEMBERS_PER_READ) {
                members.addAll(members(workspace, asked.subList(from, Math.min(from + MEMBERS_PER_READ, asked.size()))));
            }
            return members;
        }

        /** Every user needs exactly one clear answer. Anything else is a failed read, not a "no". */
        private Set<UUID> members(UUID workspace, List<UUID> users) {
            String ids = users.stream().map(UUID::toString).collect(Collectors.joining(","));
            var open = users.stream().map(UUID::toString).collect(Collectors.toCollection(HashSet::new));
            var members = new HashSet<UUID>();
            for (String line : get("auth", "members/" + workspace + "/" + ids).lines().toList()) {
                var answer = line.split(":", -1);
                if (answer.length != 2 || !open.remove(answer[0])
                        || !("true".equals(answer[1]) || "false".equals(answer[1]))) {
                    throw new IllegalStateException("Auth gave an unusable membership answer");
                }
                if ("true".equals(answer[1])) members.add(UUID.fromString(answer[0]));
            }
            if (!open.isEmpty()) throw new IllegalStateException("Auth left a membership undecided");
            return members;
        }

        @Override
        public List<UUID> currentOrderedAssigneeIds(UUID workspace, UUID task) {
            return get("board", "assignees/" + workspace + "/" + task).lines().map(UUID::fromString).toList();
        }

        @Override
        public Optional<UUID> activeBoardId(UUID workspace, UUID task) {
            return id(get("board", "task-context/" + workspace + "/" + task));
        }

        @Override
        public List<UUID> watcherIds(UUID workspace, UUID task) {
            return get("board", "watchers/" + workspace + "/" + task).lines().map(UUID::fromString).toList();
        }

        @Override
        public Optional<String> commentExcerpt(UUID workspace, UUID task, UUID comment) {
            String text = get("board", "comment-excerpt/" + workspace + "/" + task + "/" + comment);
            return text.isEmpty() ? Optional.empty() : Optional.of(text);
        }

        @Override
        public Optional<UUID> userIdByGitHubId(long githubUserId) {
            return id(get("auth", "actor/" + githubUserId));
        }

        private static Optional<UUID> id(String answer) {
            return answer.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(answer));
        }

        private String get(String owner, String resource) {
            var left = deadline == null ? READ_TIMEOUT : Duration.ofNanos(deadline - System.nanoTime());
            // An expired budget throws in ScopedReads before anything is sent.
            return reads.get(owner, resource, left.compareTo(READ_TIMEOUT) < 0 ? left : READ_TIMEOUT);
        }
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
