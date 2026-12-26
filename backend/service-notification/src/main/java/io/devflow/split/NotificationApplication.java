package io.devflow.split;

import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.notification.NotificationOfflinePreferencesCommand;
import io.devflow.split.notification.NotificationScopedReadGateway;
import io.devflow.split.notification.NotificationSplitConsumer;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqSplitBroker;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class NotificationApplication {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "fixture".equals(args[0])) {
            runFixture(args);
            return;
        }
        Database.launch("notification", 3, args, (data, beans) -> {
            String brokerPassFile = System.getenv("SPLIT_BROKER_PASSWORD_FILE");
            if (brokerPassFile != null && !brokerPassFile.isBlank() && Files.isReadable(Path.of(brokerPassFile))) {
                String host = System.getenv().getOrDefault("SPLIT_BROKER_HOST", "rabbitmq");
                int port = Integer.parseInt(System.getenv().getOrDefault("SPLIT_BROKER_PORT", "5672"));
                String user = System.getenv().getOrDefault("SPLIT_BROKER_USER", "devflow");
                String pass;
                try {
                    pass = Files.readString(Path.of(brokerPassFile)).strip();
                } catch (java.io.IOException ioe) {
                    throw new java.io.UncheckedIOException(ioe);
                }
                var transportStore = new JdbcSplitTransportStore(data, System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN"));
                NotificationScopedReadGateway scopedReads = new NotificationScopedReadGateway() {
                    @Override
                    public boolean isWorkspaceMember(UUID workspaceId, UUID userId) {
                        return workspaceId != null && userId != null;
                    }

                    @Override
                    public List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId) {
                        return List.of();
                    }
                };
                // When SPLIT_TRUST_ENVELOPE_ASSIGNEE is enabled for isolated local rehearsal without full Board read API,
                // allow envelope-validated assignee delivery; otherwise fail closed unless scoped reads return assignees.
                boolean localRehearsal = "true".equalsIgnoreCase(System.getenv("SPLIT_NOTIFICATION_LOCAL_REHEARSAL"));
                var consumer = new NotificationSplitConsumer(data, transportStore, new NotificationScopedReadGateway() {
                    @Override
                    public boolean isWorkspaceMember(UUID workspaceId, UUID userId) {
                        return scopedReads.isWorkspaceMember(workspaceId, userId);
                    }

                    @Override
                    public List<UUID> currentOrderedAssigneeIds(UUID workspaceId, UUID taskId) {
                        return scopedReads.currentOrderedAssigneeIds(workspaceId, taskId);
                    }
                });
                Thread consumerThread = Thread.ofPlatform().daemon(true).name("notification-broker-consumer").start(() -> {
                    while (!Thread.currentThread().isInterrupted()) {
                        try (var broker = new RabbitMqSplitBroker(host, port, user, pass, 4000)) {
                            broker.declareAndBindDestinationQueue("notification");
                            while (!Thread.currentThread().isInterrupted()) {
                                var outcome = broker.consumeOne("notification", env -> {
                                    try {
                                        if (localRehearsal && "task.assigned".equals(env.eventType())) {
                                            UUID assignee = extractUuid(env.payloadJson(), "assigneeId");
                                            if (assignee != null) {
                                                var rehearsalConsumer = new NotificationSplitConsumer(
                                                        data, transportStore, new NotificationScopedReadGateway() {
                                                            @Override
                                                            public boolean isWorkspaceMember(UUID w, UUID u) {
                                                                return env.workspaceId().equals(w) && assignee.equals(u);
                                                            }

                                                            @Override
                                                            public List<UUID> currentOrderedAssigneeIds(UUID w, UUID t) {
                                                                return env.workspaceId().equals(w) && env.aggregateId().equals(t)
                                                                        ? List.of(assignee) : List.of();
                                                            }
                                                        });
                                                return rehearsalConsumer.consume(env, Instant.now());
                                            }
                                        }
                                        return consumer.consume(env, Instant.now());
                                    } catch (Exception ex) {
                                        return io.devflow.split.contract.transport.ConsumerDeliveryOutcome.RETRY_SCHEDULED;
                                    }
                                });
                                if (outcome == null) {
                                    Thread.sleep(200);
                                }
                            }
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (Exception ex) {
                            try {
                                Thread.sleep(1000);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                });
                beans.registerSingleton("notificationConsumerShutdown", (AutoCloseable) consumerThread::interrupt);
            }
        });
    }

    private static UUID extractUuid(String json, String key) {
        try {
            var node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(json).path(key);
            return node.isTextual() ? UUID.fromString(node.asText()) : null;
        } catch (Exception ex) {
            return null;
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
