package io.devflow.ai.internal.mcp;

import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Locale;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The MCP error contract (T-035, design D5): every tool runs through {@link #call}, which turns any failure into
 * a {@link McpToolException} whose message is {@code CODE: short generic text}. The SDK returns that message to the
 * agent as the tool's error result, so nothing else (exception class, stack trace, SQL, prompt, another user's
 * data) can reach it. Also records {@code devflow.ai.mcp.tool{tool,outcome}} and
 * {@code devflow.ai.mcp.tool.duration{tool}}.
 */
@Component
public class McpToolErrors {

    /** Stable codes agents can branch on. */
    public enum Code {
        UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, INVALID_INPUT, RATE_LIMITED, UNAVAILABLE;

        String outcome() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public static final String CALLS = "devflow.ai.mcp.tool";
    public static final String DURATION = "devflow.ai.mcp.tool.duration";

    private static final Logger log = LoggerFactory.getLogger(McpToolErrors.class);

    private static final String UNAUTHENTICATED_TEXT = "A valid personal access token is required.";
    private static final String FORBIDDEN_TEXT = "You do not have access to this workspace.";
    private static final String UNAVAILABLE_TEXT = "DevFlow could not complete the request. Please try again later.";

    private final MeterRegistry registry;

    public McpToolErrors(ObjectProvider<MeterRegistry> registry) {
        this.registry = registry.getIfAvailable(SimpleMeterRegistry::new);
    }

    /** Runs one tool call with the error contract and metrics. */
    public <T> T call(String tool, Supplier<T> body) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        // The SDK runs tools on pooled threads: start without a stale caller in the MDC, and clear it afterwards.
        MDC.remove("userId");
        try {
            return body.get();
        } catch (Error error) {
            outcome = Code.UNAVAILABLE.outcome();
            log.error("MCP tool failed tool={} userId={} errorType={}",
                    tool, MDC.get("userId"), error.getClass().getSimpleName());
            throw error;
        } catch (RuntimeException failure) {
            McpToolException mapped = map(failure);
            outcome = mapped.code().outcome();
            if (mapped.code() == Code.UNAVAILABLE) {
                log.error("MCP tool failed tool={} userId={} exceptionType={}",
                        tool, MDC.get("userId"), failure.getClass().getSimpleName());
            } else {
                log.info("MCP tool refused tool={} userId={} outcome={}", tool, MDC.get("userId"), outcome);
            }
            throw mapped;
        } finally {
            MDC.remove("userId");
            registry.counter(CALLS, "tool", tool, "outcome", outcome).increment();
            sample.stop(Timer.builder(DURATION)
                    .description("MCP tool call latency")
                    .tag("tool", tool)
                    .register(registry));
        }
    }

    /** An {@code INVALID_INPUT} error for argument checks done in the MCP adapter. {@code detail} must be fixed text. */
    public static McpToolException invalidInput(String detail) {
        return new McpToolException(Code.INVALID_INPUT, detail);
    }

    /** Maps any failure to its coded, client-safe tool error. */
    public static McpToolException map(Throwable failure) {
        if (failure instanceof McpToolException already) {
            return already;
        }
        if (failure instanceof AiApiException api) {
            return switch (api.status()) {
                case UNAUTHORIZED -> new McpToolException(Code.UNAUTHENTICATED, UNAUTHENTICATED_TEXT);
                case FORBIDDEN -> new McpToolException(Code.FORBIDDEN, FORBIDDEN_TEXT);
                // Not-found and bad-request details are fixed server-side strings (never request data).
                case NOT_FOUND -> new McpToolException(Code.NOT_FOUND, api.getMessage());
                case BAD_REQUEST -> new McpToolException(Code.INVALID_INPUT, api.getMessage());
                case TOO_MANY_REQUESTS -> new McpToolException(Code.RATE_LIMITED,
                        "Too many AI requests. Retry after " + retryAfter(api) + " seconds.");
                default -> new McpToolException(Code.UNAVAILABLE, UNAVAILABLE_TEXT);
            };
        }
        if (failure instanceof AiPromptRejectedException) {
            return new McpToolException(Code.INVALID_INPUT, "The request is empty or too large for the AI assistant.");
        }
        return new McpToolException(Code.UNAVAILABLE, UNAVAILABLE_TEXT);
    }

    private static long retryAfter(AiApiException api) {
        return api.retryAfterSeconds() != null ? Math.max(1, api.retryAfterSeconds()) : 60;
    }

    /** A coded MCP tool error; its message is what the agent sees. Carries no cause and no stack trace. */
    public static final class McpToolException extends RuntimeException {

        private final Code code;

        McpToolException(Code code, String text) {
            super(code.name() + ": " + text, null, false, false);
            this.code = code;
        }

        public Code code() {
            return code;
        }
    }
}
