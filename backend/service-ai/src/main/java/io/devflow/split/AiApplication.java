package io.devflow.split;

import io.devflow.split.ai.AiWorkspaceErasure;
import java.util.Map;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import io.devflow.split.ai.AiCiSummaryJobs;
import io.devflow.split.ai.AiOfflineReplayCommand;
import io.devflow.split.ai.AiSummaryJobCommand;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.RabbitMqOutboxRelayWorker;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import javax.sql.DataSource;

public final class AiApplication {
    /** The open AI routes. They need no broker, and of the database only the stored CI summaries. */
    static void registerRest(SingletonBeanRegistry beans) {
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(AiOwnerConfiguration.class);
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && ("replay".equals(args[0]) || "ci-summaries".equals(args[0]))) {
            String file = System.getenv("SPLIT_OPERATOR_REPLAY_TOKEN_FILE");
            Path token = file == null ? null : Path.of(file);
            int exit;
            try (var data = Database.openRuntimeDataSource("ai", 2)) {
                exit = "replay".equals(args[0]) ? AiOfflineReplayCommand.run(data, token, args)
                        : AiSummaryJobCommand.run(data, token, args);
            }
            System.exit(exit);
        }
        Database.launch("ai", 3, args, (data, beans) -> {
            beans.registerSingleton("aiDataSource", data);
            registerRest(beans);
            if (System.getenv("SPLIT_BROKER_PASSWORD_FILE") != null) {
                var reads = new ScopedReads("ai");
                registerEvents(beans, data, reads);
                beans.registerSingleton("erasureCalls", ErasureCalls.serve("ai", reads, erasers(data)));
            }
        });
    }

    static Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers(DataSource data) {
        return Map.of(ErasureCalls.Subject.WORKSPACE, workspace -> {
            AiWorkspaceErasure.erase(data, workspace);
            return ErasureCalls.Answer.ERASED;
        });
    }

    /** The consumer, the relay, the summary jobs and the timers of the deadline-risk scan. */
    static void registerEvents(SingletonBeanRegistry beans, DataSource data, ScopedReads reads) {
        var store = new JdbcSplitTransportStore(data, null);
        var consumer = new AiCiSummaryJobs(data, store, signal -> Optional.empty(), null, Clock.systemUTC(),
                Duration.ofSeconds(15));
        var meters = Management.meters(beans);
        beans.registerSingleton("aiCiEvents", BrokerLoop.consume("ai", meters, store, consumer::consume));
        beans.registerSingleton("aiSummaryRelay", BrokerLoop.start("ai-relay", meters, broker -> {
            broker.declareAndBindDestinationQueue("notification");
            var relay = new RabbitMqOutboxRelayWorker(store, broker, Clock.systemUTC());
            while (!Thread.currentThread().isInterrupted()) {
                if (!relay.relayOne()) Thread.sleep(300);
            }
        }));
        registerSummaryJobs(beans, data, store, reads);
        registerRiskJobs(beans);
    }

    /** The deadline-risk scan and the purge of its data. */
    static void registerRiskJobs(SingletonBeanRegistry beans) {
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(AiRiskJobs.class);
    }

    static void registerSummaryJobs(SingletonBeanRegistry beans, DataSource data, JdbcSplitTransportStore store,
            ScopedReads reads) {
        // Built with the other beans, because only they know whether there is a provider key.
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).registerBean(AiSummaryWorker.class,
                "aiSummaryJobs", () -> new AiSummaryWorker(
                        (BeanFactory) beans, data, store, reads, Management.meters(beans)));
    }
}
