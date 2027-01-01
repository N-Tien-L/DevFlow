package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.devflow.board.api.OpenTaskDeadline;
import io.devflow.notification.internal.ChatWebhookQueue;
import io.devflow.common.event.RiskDeadlineFlaggedEvent;
import io.devflow.notification.api.NotificationDetails;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.DeadlineDigest;
import io.devflow.notification.internal.NotificationDelivery;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.notification.NotificationErasure;
import io.devflow.split.notification.NotificationOfflinePreferencesCommand;
import io.devflow.split.notification.NotificationOfflineReplayCommand;
import io.devflow.split.notification.NotificationScopedReadGateway;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.scheduling.annotation.Scheduled;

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
                new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans)
                        .register(CiAlertSweep.class, DeadlineDigestSweep.class, InboxEvents.class);
                beans.registerSingleton("erasureCalls",
                        ErasureCalls.serve("notification", new ScopedReads("notification"), erasers(data)));
            }
        });
    }

    /** Sends the held CI alerts that are due. */
    static class CiAlertSweep {
        private volatile NotificationSplitConsumer consumer;

        void of(NotificationSplitConsumer live) {
            consumer = live;
        }

        @Scheduled(fixedDelayString = "${devflow.notification.ci-alert.sweep-delay:PT5S}")
        public void run() {
            var live = consumer;
            if (live != null) {
                live.sendDueCiAlerts(Instant.now());
            }
        }
    }

    /** Sends the collected deadline alerts that are due, also when nothing new is collected. */
    static class DeadlineDigestSweep {
        private volatile DeadlineDigest digest;

        void of(DeadlineDigest live) {
            digest = live;
        }

        @Scheduled(fixedDelayString = "${devflow.notification.deadline-digest.sweep-delay:PT1M}")
        public void run() {
            var live = digest;
            if (live != null) {
                live.run(Instant.now());
            }
        }
    }

    static DeadlineDigest deadlineDigest(DataSource data, NotificationScopedReadGateway reads,
            DeadlineDigest.Sent sent, ZoneId zone, MeterRegistry meters) {
        var jdbc = new JdbcTemplate(data);
        return new DeadlineDigest(jdbc, new DataSourceTransactionManager(data), new DeadlineDigest.Owners() {
            @Override
            public boolean isMember(UUID workspace, UUID user) {
                return reads.currentMembers(workspace, Set.of(user)).contains(user);
            }

            @Override
            public List<OpenTaskDeadline> openTasks(UUID workspace, Set<UUID> tasks) {
                return reads.openTaskDeadlines(workspace, tasks);
            }

            // An erasure that starts later deletes the waiting rows first and the inbox after them, in one transaction.
            @Override
            public boolean writable(UUID workspace) {
                return Boolean.FALSE.equals(jdbc.execute(
                        (ConnectionCallback<Boolean>) conn -> ErasedWorkspaces.contains(conn, workspace)));
            }
        }, sent, zone, meters);
    }

    /** Starts consuming once the push dispatcher exists. {@link Management} stops it before the pool closes. */
    static class InboxEvents {
        @Bean(destroyMethod = "")
        AutoCloseable inboxEvents(DataSource data, ScopedReads reads, NotificationDelivery delivery,
                ChatWebhookQueue chat, RealtimeRelay relay, MeterRegistry meters, CiAlertSweep sweep,
                DeadlineDigestSweep digests, Environment env) {
            var store = new JdbcSplitTransportStore(data, System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN"));
            var gateway = scopedGateway(reads);
            var phone = phone(delivery, gateway);
            digests.of(deadlineDigest(data, gateway, (recipient, alert) -> {
                relay.publish(RealtimeTarget.NOTIFICATIONS, recipient, alert);
                phone.push(DeadlineDigest.TYPE, recipient, null, alert);
            }, env.getProperty("devflow.notification.deadline-digest.time-zone", ZoneId.class, ZoneOffset.UTC), meters));
            var consumer = consumer(data, store, gateway, relay, phone).withChat(chat)
                    .holdingCiAlerts(env.getProperty("devflow.notification.ci-alert.delay", Duration.class,
                            Duration.ofMinutes(5)), meters);
            if (env.getProperty("devflow.notification.deadline-digest.enabled", Boolean.class, true)) {
                consumer = consumer.collectingDeadlines();
            }
            sweep.of(consumer);
            return BrokerLoop.consume("notification", meters, store, consumer::consume);
        }
    }

    static Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers(DataSource data) {
        return Map.of(ErasureCalls.Subject.WORKSPACE, workspace -> {
            NotificationErasure.eraseWorkspace(data, workspace);
            return ErasureCalls.Answer.ERASED;
        }, ErasureCalls.Subject.USER, user -> {
            NotificationErasure.eraseUser(data, user);
            return ErasureCalls.Answer.ERASED;
        });
    }

    static NotificationSplitConsumer consumer(DataSource data, JdbcSplitTransportStore store,
            NotificationScopedReadGateway reads, RealtimeRelay relay, NotificationSplitConsumer.AlertPush phone) {
        return new NotificationSplitConsumer(data, store, reads, phone,
                (recipient, stored) -> relay.publish(RealtimeTarget.NOTIFICATIONS, recipient, stored));
    }

    /** Pushes wait in a queue, so Auth confirms the recipient's membership again right before each one is sent. */
    static NotificationSplitConsumer.AlertPush phone(NotificationDelivery delivery, NotificationScopedReadGateway reads) {
        return new NotificationSplitConsumer.AlertPush() {
            @Override
            public void push(String type, UUID recipient, UUID board, NotificationResponse item) {
                push(type, recipient, board, item, null);
            }

            @Override
            public void push(String type, UUID recipient, UUID board, NotificationResponse item,
                    RiskDeadlineFlaggedEvent.Severity severity) {
                delivery.push(type, recipient, board, item, severity,
                        () -> workspaces(item).stream().allMatch(
                                workspace -> reads.currentMembers(workspace, Set.of(recipient)).contains(recipient)));
            }
        };
    }

    /** A collected deadline alert may name tasks of several workspaces. */
    private static Set<UUID> workspaces(NotificationResponse item) {
        return item.workspaceId() != null ? Set.of(item.workspaceId())
                : item.details().tasks().stream().map(NotificationDetails.Task::workspaceId).collect(Collectors.toSet());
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
        private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule()).build();

        @Override
        public NotificationScopedReadGateway within(Duration budget) {
            return new OwnerGateway(reads, System.nanoTime() + budget.toNanos());
        }

        @Override
        public Set<UUID> currentMembers(UUID workspace, Collection<UUID> users) {
            var asked = List.copyOf(new LinkedHashSet<>(users));
            var members = new HashSet<UUID>();
            for (int from = 0; from < asked.size(); from += OwnerAnswers.IDS_PER_READ) {
                members.addAll(members(workspace, asked.subList(from, Math.min(from + OwnerAnswers.IDS_PER_READ, asked.size()))));
            }
            return members;
        }

        private Set<UUID> members(UUID workspace, List<UUID> users) {
            var members = new HashSet<UUID>();
            OwnerAnswers.perId(get("auth", "members/" + workspace + "/" + OwnerAnswers.list(users)), users)
                    .forEach((user, member) -> {
                        if (OwnerAnswers.decision(member)) members.add(user);
                    });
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
        public Optional<String> taskTitle(UUID workspace, UUID task) {
            String title = get("board", "task-title/" + workspace + "/" + task);
            return title.isEmpty() ? Optional.empty() : Optional.of(title);
        }

        @Override
        public Optional<TaskDeadline> taskDeadline(UUID workspace, UUID task) {
            String answer = get("board", "task-deadline/" + workspace + "/" + task);
            if (answer.isEmpty()) return Optional.empty();
            String[] parts = answer.split("/", -1);
            if (parts.length != 2) throw new IllegalStateException("Owner read unavailable");
            return Optional.of(new TaskDeadline(UUID.fromString(parts[0]), Instant.parse(parts[1])));
        }

        @Override
        public List<OpenTaskDeadline> openTaskDeadlines(UUID workspace, Collection<UUID> tasks) {
            try {
                var answer = JSON.readValue(get("board", "task-deadlines/" + workspace + "/" + OwnerAnswers.list(tasks)),
                        new TypeReference<List<OpenTaskDeadline>>() { });
                if (answer.stream().map(OpenTaskDeadline::taskId).distinct().filter(tasks::contains).count()
                        != answer.size()) {
                    throw new IllegalStateException("Owner read unavailable");
                }
                return answer;
            } catch (JsonProcessingException | NullPointerException broken) {
                throw new IllegalStateException("Owner read unavailable");
            }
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
