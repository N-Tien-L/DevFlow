package io.devflow.ai.internal.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.mcp.McpToolErrors.Code;
import io.devflow.ai.internal.mcp.McpToolErrors.McpToolException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class McpToolErrorsTest {

    private static final String SECRET = "user question: drop the payments table; sk-live-123";

    @Test
    void mapsEveryAiApiExceptionFactoryToItsCode() {
        assertCode(AiApiException.authenticationRequired(), Code.UNAUTHENTICATED);
        assertCode(AiApiException.forbidden(), Code.FORBIDDEN);
        assertCode(AiApiException.badRequest("AI_QUESTION_TOO_LONG", "Question must not exceed 500 characters."),
                Code.INVALID_INPUT);
        assertCode(AiApiException.rateLimited(42), Code.RATE_LIMITED);
        assertCode(AiApiException.outputInvalid(), Code.UNAVAILABLE);
        assertCode(AiApiException.membershipCheckUnavailable(), Code.UNAVAILABLE);
        assertCode(AiApiException.projectDataUnavailable(), Code.UNAVAILABLE);
        assertCode(AiApiException.notFound("CI_SUMMARY_NOT_FOUND", "No summary yet."), Code.NOT_FOUND);
    }

    @Test
    void messagesCarryTheCodeAndFixedText() {
        assertThat(McpToolErrors.map(AiApiException.forbidden()).getMessage())
                .isEqualTo("FORBIDDEN: You do not have access to this workspace.");
        assertThat(McpToolErrors.map(AiApiException.rateLimited(42)).getMessage())
                .isEqualTo("RATE_LIMITED: Too many AI requests. Retry after 42 seconds.");
        assertThat(McpToolErrors.map(AiApiException.badRequest("X", "Question is required.")).getMessage())
                .isEqualTo("INVALID_INPUT: Question is required.");
        assertThat(McpToolErrors.invalidInput("projectId must be a UUID.").getMessage())
                .isEqualTo("INVALID_INPUT: projectId must be a UUID.");
    }

    @Test
    void providerTimeoutAndPromptRejectionAreSafe() {
        McpToolException timeout = McpToolErrors.map(
                new AiProviderUnavailableException(5, new TimeoutException("read timed out after prompt " + SECRET)));
        McpToolException rejected = McpToolErrors.map(new AiPromptRejectedException("AI_PROMPT_TOO_LARGE", SECRET));

        assertThat(timeout.code()).isEqualTo(Code.UNAVAILABLE);
        assertThat(rejected.code()).isEqualTo(Code.INVALID_INPUT);
        assertSafe(timeout);
        assertSafe(rejected);
    }

    @Test
    void anythingElseIsUnavailableWithoutDetails() {
        for (RuntimeException failure : new RuntimeException[] {
                new IllegalStateException(SECRET),
                new RuntimeException(new SQLException("SELECT * FROM tasks WHERE title = '" + SECRET + "'")),
                new NullPointerException()}) {
            McpToolException mapped = McpToolErrors.map(failure);

            assertThat(mapped.code()).isEqualTo(Code.UNAVAILABLE);
            assertSafe(mapped);
        }
    }

    @Test
    void callRecordsTheOutcomeAndRethrowsTheCodedError() {
        MeterRegistry meters = new SimpleMeterRegistry();
        McpToolErrors errors = new McpToolErrors(beanFactory(meters).getBeanProvider(MeterRegistry.class));

        assertThat(errors.call("queryProject", () -> "ok")).isEqualTo("ok");
        assertThatThrownBy(() -> errors.call("queryProject", () -> {
            throw AiApiException.forbidden();
        })).isInstanceOf(McpToolException.class).hasMessageStartingWith("FORBIDDEN: ");

        assertThat(meters.get(McpToolErrors.CALLS).tags("tool", "queryProject", "outcome", "success").counter()
                .count()).isEqualTo(1);
        assertThat(meters.get(McpToolErrors.CALLS).tags("tool", "queryProject", "outcome", "forbidden").counter()
                .count()).isEqualTo(1);
        assertThat(meters.get(McpToolErrors.DURATION).tags("tool", "queryProject").timer().count()).isEqualTo(2);
    }

    private static void assertCode(RuntimeException failure, Code code) {
        McpToolException mapped = McpToolErrors.map(failure);
        assertThat(mapped.code()).as(failure.getMessage()).isEqualTo(code);
        assertThat(mapped.getMessage()).startsWith(code.name() + ": ");
        assertSafe(mapped);
    }

    private static void assertSafe(McpToolException mapped) {
        assertThat(mapped.getMessage())
                .doesNotContain(SECRET)
                .doesNotContain("Exception")
                .doesNotContain("SELECT")
                .doesNotContain("sk-live");
        assertThat(mapped.getCause()).isNull();
        assertThat(mapped.getStackTrace()).isEmpty();
    }

    private static StaticListableBeanFactory beanFactory(MeterRegistry meters) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        factory.addBean("meterRegistry", meters);
        return factory;
    }
}
