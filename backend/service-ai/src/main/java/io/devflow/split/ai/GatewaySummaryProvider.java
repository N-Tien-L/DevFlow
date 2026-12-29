package io.devflow.split.ai;

import io.devflow.ai.internal.ci.CiSummaryGenerator;
import io.devflow.ai.internal.ci.CiSummaryValidator;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.llm.AiCallBudget;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.util.LogSanitizer;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** The configured provider behind the monolith's prompt, limits, answer check and circuit breaker. */
public final class GatewaySummaryProvider implements AiCiSummaryJobs.Provider {
    private static final Duration LONGEST = Duration.ofSeconds(60);
    private final CiSummaryGenerator generator;
    private final AiMetrics metrics;
    private final String id;
    private final int calls;
    private final Duration callTimeout;

    public GatewaySummaryProvider(AiChatGateway gateway, LogSanitizer sanitizer, AiProperties properties,
            AiMetrics metrics) {
        this.generator = new CiSummaryGenerator(gateway, sanitizer, new CiSummaryValidator(properties), properties);
        this.metrics = metrics;
        this.id = "gateway:" + properties.getProvider().name().toLowerCase(java.util.Locale.ROOT);
        this.calls = properties.getResilience().getMaxAttempts();
        this.callTimeout = properties.endpoint(properties.getProvider()).getReadTimeout();
    }

    /** Room for every permitted call. A call that no longer fits is not started. */
    public Duration timeout() {
        Duration all = callTimeout.multipliedBy(calls).plusSeconds(5);
        return all.compareTo(LONGEST) < 0 ? all : LONGEST;
    }

    @Override public String id() { return id; }
    @Override public boolean billable() { return true; }

    @Override
    public String summarize(UUID attemptKey, AiCiSummaryJobs.Signal signal, String excerpt)
            throws AiCiSummaryJobs.NoSummary {
        try (var budget = AiCallBudget.open(calls, Instant.now().plus(timeout()), callTimeout)) {
            var generated = generator.generate(
                    signal.pipelineId().toString(), signal.repo(), signal.commitSha(), excerpt);
            // The caller keeps the job as uncertain. It must not be asked, or paid for, again.
            if (generated.resultUnknown()) throw new IllegalStateException("The provider's result is unknown");
            metrics.ciSummary(generated.metricResult());
            if (generated.source() != CiSummarySource.LLM) throw new AiCiSummaryJobs.NoSummary();
            return generated.summaryMarkdown();
        }
    }

    /** The provider cannot look up an earlier request, so an uncertain job needs an operator. */
    @Override public Optional<String> reconcile(UUID attemptKey) { return Optional.empty(); }
}
