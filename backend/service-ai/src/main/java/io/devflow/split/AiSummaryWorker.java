package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.llm.AiProviderInfo;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.split.ai.AiCiSummaryJobs;
import io.devflow.split.ai.GatewaySummaryProvider;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;

/**
 * The one loop that runs CI summary jobs. It has its own thread, so jobs take no request thread, and it makes one
 * provider call at a time. Without a provider the jobs wait in the database.
 */
final class AiSummaryWorker implements SmartInitializingSingleton, AutoCloseable {
    private static final String FIXTURE = "SPLIT_AI_DETERMINISTIC_FIXTURE";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AiCiSummaryJobs jobs;
    private final boolean enabled;
    private final MeterRegistry meters;
    private AutoCloseable running = () -> {};
    private AutoCloseable counting = () -> {};
    private final AtomicReference<Double> uncertain = new AtomicReference<>(Double.NaN);

    AiSummaryWorker(BeanFactory beans, DataSource data, JdbcSplitTransportStore store, ScopedReads reads,
            MeterRegistry meters) {
        boolean fixture = "true".equals(beans.getBean(Environment.class).getProperty(FIXTURE));
        boolean real = !beans.getBean(AiProviderInfo.class).isDeterministic();
        if (fixture && real) {
            throw new IllegalStateException(FIXTURE + " is set although a provider key is present. Remove one of them");
        }
        var sanitizer = beans.getBean(LogSanitizer.class);
        AiCiSummaryJobs.Provider provider = null;
        Duration timeout = Duration.ofSeconds(15);
        if (real) {
            var gateway = new GatewaySummaryProvider(beans.getBean(AiChatGateway.class), sanitizer,
                    beans.getBean(AiProperties.class), beans.getBean(AiMetrics.class));
            provider = gateway;
            timeout = gateway.timeout();
        } else if (fixture) {
            provider = new IsolatedSummaryFixture();
        }
        this.enabled = provider != null;
        this.meters = meters;
        this.jobs = new AiCiSummaryJobs(data, store, signal -> excerpt(reads, signal), provider, Clock.systemUTC(),
                timeout, sanitizer);
        Gauge.builder("devflow.split.ai.jobs.uncertain", uncertain, AtomicReference::get)
                .description("CI summaries whose provider result is unknown; each one needs an operator")
                .register(meters);
    }

    /** Replaces a fallback summary if the provider answers now; the analysis goes on without it otherwise. */
    void refresh(UUID workspace, UUID pipeline) {
        try {
            jobs.refresh(workspace, pipeline);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            LoggerFactory.getLogger(AiSummaryWorker.class).warn(
                    "CI summary could not be repeated workspaceId={} pipelineId={} exceptionType={}", workspace,
                    pipeline, unavailable.getClass().getSimpleName());
        }
    }

    private static Optional<AiCiSummaryJobs.Excerpt> excerpt(ScopedReads reads, AiCiSummaryJobs.Signal signal)
            throws Exception {
        var response = JSON.readTree(reads.get("gitci", "excerpt/" + signal.workspaceId()
                + "/" + signal.pipelineId() + "/" + signal.failureId()));
        if (response.isNull()) return Optional.empty();
        return Optional.of(new AiCiSummaryJobs.Excerpt(
                response.path("content").textValue(), Instant.parse(response.path("expiresAt").asText())));
    }

    @Override
    public void afterSingletonsInstantiated() {
        // A scrape must not wait for the database, so it reads the stored number. Unknown is NaN.
        counting = BrokerLoop.stopping(Thread.ofPlatform().daemon(true).name("ai-uncertain-count").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    uncertain.set((double) jobs.uncertain());
                } catch (RuntimeException unavailable) {
                    uncertain.set(Double.NaN);
                }
                try {
                    Thread.sleep(5_000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }));
        if (!enabled) return;
        var errors = meters.counter("devflow.split.ai.jobs.errors");
        running = BrokerLoop.stopping(Thread.ofPlatform().daemon(true).name("ai-ci-summary-jobs").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    if (jobs.runOne()) continue;
                } catch (Exception unavailable) {
                    errors.increment();
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }));
    }

    @Override
    public void close() throws Exception {
        try {
            counting.close();
        } finally {
            running.close();
        }
    }

    private static final class IsolatedSummaryFixture implements AiCiSummaryJobs.Provider {
        @Override public String id() { return "isolated-deterministic-fixture"; }
        @Override public boolean billable() { return false; }

        @Override
        public String summarize(UUID attemptKey, AiCiSummaryJobs.Signal signal, String excerpt) {
            String firstLine = excerpt.lines().map(String::strip).filter(line -> !line.isEmpty())
                    .findFirst().orElse("");
            return "Deterministic QA fixture\n- CI excerpt: " + AiTextSanitizer.truncate(firstLine, 160);
        }

        @Override public Optional<String> reconcile(UUID attemptKey) { return Optional.empty(); }
    }
}
