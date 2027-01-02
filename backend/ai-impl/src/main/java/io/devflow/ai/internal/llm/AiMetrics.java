package io.devflow.ai.internal.llm;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Micrometer meters for LLM calls (exported via /actuator/prometheus). Falls back to an in-memory
 * registry when no exporter is configured (module slice tests).
 */
@Component
public class AiMetrics {

    /** Buckets for a latency percentile, up to the read timeout of a provider. A short list keeps the series few. */
    private static final Duration[] LATENCY_BUCKETS = Arrays.stream(new int[] {500, 1_000, 2_000, 4_000, 8_000,
            15_000, 30_000, 60_000}).mapToObj(Duration::ofMillis).toArray(Duration[]::new);

    private final MeterRegistry registry;

    public AiMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this.registry = registryProvider.getIfAvailable(SimpleMeterRegistry::new);
    }

    Timer.Sample start() {
        return Timer.start(registry);
    }

    /** {@code result}: success | error | circuit_open | rejected | invalid_output */
    void request(AiFeature feature, String result, Timer.Sample sample) {
        registry.counter("devflow.ai.requests", "feature", feature.tag(), "result", result).increment();
        sample.stop(Timer.builder("devflow.ai.request.latency")
                .description("End-to-end LLM call latency, including retries")
                .tags("feature", feature.tag(), "result", result)
                .serviceLevelObjectives(LATENCY_BUCKETS)
                .register(registry));
    }

    void tokens(AiFeature feature, int promptTokens, int completionTokens) {
        registry.counter("devflow.ai.tokens", "feature", feature.tag(), "type", "prompt").increment(promptTokens);
        registry.counter("devflow.ai.tokens", "feature", feature.tag(), "type", "completion")
                .increment(completionTokens);
    }

    public void ciSummary(String result) {
        registry.counter("devflow.ai.ci_summary", "result", result).increment();
    }

    /** {@code reason}: validation_failed | invalid_json */
    public void recordBreakdownRepairRetry(String reason) {
        String normalized = switch (reason == null ? "" : reason) {
            case "validation_failed", "invalid_json" -> reason;
            default -> "other";
        };
        registry.counter("devflow.ai.breakdown.repair_retries", "reason", normalized).increment();
    }

    public void recordBreakdownWastedTokens(int promptTokens, int completionTokens) {
        if (promptTokens > 0) {
            registry.counter("devflow.ai.breakdown.wasted_tokens", "type", "prompt").increment(promptTokens);
        }
        if (completionTokens > 0) {
            registry.counter("devflow.ai.breakdown.wasted_tokens", "type", "completion").increment(completionTokens);
        }
    }

    public void recordStructuredOutputFallback(AiFeature feature) {
        Objects.requireNonNull(feature, "feature");
        registry.counter("devflow.ai.structured_output.fallbacks", "feature", feature.tag()).increment();
    }

    /** {@code reason}: unanswerable | missing_element | loose_abstention | nli_rejected | nli_not_run | exhausted | other */
    public void recordQaAbstention(String reason) {
        String normalized = switch (reason == null ? "" : reason) {
            case "unanswerable", "missing_element", "loose_abstention", "nli_rejected", "nli_not_run", "exhausted" -> reason;
            default -> "other";
        };
        registry.counter("devflow.ai.qa.abstentions", "reason", normalized).increment();
    }

    /** How many earlier turns a chat question used: 0 to 3. */
    public void recordChatHistory(int turns) {
        registry.counter("devflow.ai.chat.history", "turns", Integer.toString(turns)).increment();
    }

    /** {@code outcome}: supported | rejected | fail_open | no_call_left | other */
    public void recordQaNliCheck(String outcome) {
        String normalized = switch (outcome == null ? "" : outcome) {
            case "supported", "rejected", "fail_open", "no_call_left" -> outcome;
            default -> "other";
        };
        registry.counter("devflow.ai.qa.nli_checks", "outcome", normalized).increment();
    }
}
