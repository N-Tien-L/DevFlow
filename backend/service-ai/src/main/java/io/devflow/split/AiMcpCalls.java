package io.devflow.split;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiCallBudget;
import io.devflow.ai.internal.mcp.McpToolErrors;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;

/** Runs every tool with the caller's scope, a deadline, a limit of provider calls and a last membership check. */
final class AiMcpCalls extends McpToolErrors {
    /** Time kept after the last provider call for the membership check. */
    private static final Duration RECHECK = Duration.ofSeconds(4);

    private final AiMcpReads reads;
    private final AiProperties properties;

    AiMcpCalls(ObjectProvider<MeterRegistry> meters, AiMcpReads reads, AiProperties properties) {
        super(meters);
        this.reads = reads;
        this.properties = properties;
    }

    @Override
    public <T> T call(String tool, Supplier<T> body) {
        return super.call(tool, () -> {
            var caller = McpToolCaller.current();
            if (!caller.scopes().contains(McpToolCaller.SCOPE)) throw AiApiException.forbidden();
            if (!Instant.now().isBefore(caller.deadline())) throw AiApiException.membershipCheckUnavailable();
            var provider = properties.endpoint(properties.getProvider());
            try (var budget = AiCallBudget.open(properties.getResilience().getMaxAttempts(),
                    caller.deadline().minus(RECHECK), provider == null ? Duration.ZERO : provider.getReadTimeout());
                    var call = reads.open(tool, caller)) {
                T answer = body.get();
                call.release();
                return answer;
            }
        });
    }
}
