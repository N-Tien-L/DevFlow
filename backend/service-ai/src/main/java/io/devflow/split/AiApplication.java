package io.devflow.split;

import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.ai.AiCiSummaryJobs;
import io.devflow.split.ai.AiOfflineReplayCommand;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqOutboxRelayWorker;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public final class AiApplication {
    /** The open AI routes. They need no broker, and of the database only the stored CI summaries. */
    static void registerRest(SingletonBeanRegistry beans) {
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(AiOwnerConfiguration.class);
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "replay".equals(args[0])) {
            String token = System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN_FILE");
            int exit;
            try (var data = Database.openRuntimeDataSource("ai", 2)) {
                exit = AiOfflineReplayCommand.run(data, token == null ? null : Path.of(token), args);
            }
            System.exit(exit);
        }
        Database.launch("ai", 3, args, (data, beans) -> {
            beans.registerSingleton("aiDataSource", data);
            registerRest(beans);
            if (System.getenv("SPLIT_BROKER_PASSWORD_FILE") == null) return;
            var clock = Clock.systemUTC();
            var store = new JdbcSplitTransportStore(data, System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN"));
            var reads = new ScopedReads("ai");
            var json = new ObjectMapper();
            AiCiSummaryJobs.Provider provider = "true".equals(System.getenv("SPLIT_AI_DETERMINISTIC_FIXTURE"))
                    ? new IsolatedSummaryFixture() : null;
            var jobs = new AiCiSummaryJobs(data, store, signal -> {
                var response = json.readTree(reads.get("gitci", "excerpt/" + signal.workspaceId()
                        + "/" + signal.pipelineId() + "/" + signal.failureId()));
                if (response.isNull()) return Optional.empty();
                return Optional.of(new AiCiSummaryJobs.Excerpt(
                        response.path("content").textValue(), Instant.parse(response.path("expiresAt").asText())));
            }, provider, clock, Duration.ofSeconds(15));

            var meters = Management.meters(beans);
            beans.registerSingleton("aiCiEvents", BrokerLoop.consume("ai", meters, store, jobs::consume));
            beans.registerSingleton("aiSummaryRelay", BrokerLoop.start("ai-relay", meters, broker -> {
                broker.declareAndBindDestinationQueue("notification");
                var relay = new RabbitMqOutboxRelayWorker(store, broker, clock);
                while (!Thread.currentThread().isInterrupted()) {
                    if (!relay.relayOne()) Thread.sleep(300);
                }
            }));
            if (provider != null) {
                var workerErrors = meters.counter("devflow.split.ai.jobs.errors");
                var worker = Thread.ofPlatform().daemon(true).name("ai-ci-summary-jobs").start(() -> {
                    while (!Thread.currentThread().isInterrupted()) {
                        try {
                            if (jobs.runOne()) continue;
                        } catch (Exception unavailable) {
                            workerErrors.increment();
                        }
                        try {
                            Thread.sleep(500);
                        } catch (InterruptedException stop) {
                            return;
                        }
                    }
                });
                beans.registerSingleton("aiSummaryJobs", BrokerLoop.stopping(worker));
            }
        });
    }

    private static final class IsolatedSummaryFixture implements AiCiSummaryJobs.Provider {
        @Override public String id() { return "isolated-deterministic-fixture"; }
        @Override public boolean billable() { return false; }

        @Override
        public String summarize(UUID attemptKey, String excerpt) {
            String firstLine = excerpt.lines().map(String::strip).filter(line -> !line.isEmpty())
                    .findFirst().orElse("");
            return "Deterministic QA fixture\n- CI excerpt: "
                    + io.devflow.ai.internal.security.AiTextSanitizer.truncate(firstLine, 160);
        }

        @Override public Optional<String> reconcile(UUID attemptKey) { return Optional.empty(); }
    }
}
