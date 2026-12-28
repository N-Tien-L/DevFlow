package io.devflow.ai.internal.ci;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.internal.ci.CiSummaryGenerator.Generated;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/** Which failures may hide a paid answer. A wrong "known" here would publish a fallback over it. */
class CiSummaryGeneratorTest {

    @Test
    void aRequestThatMayHaveBeenAnsweredHasAnUnknownResult() {
        for (Throwable cause : List.of(
                new ResourceAccessException("timeout", new HttpTimeoutException("request timed out")),
                new ResourceAccessException("timeout", new SocketTimeoutException("read timed out")),
                new RestClientException("body", new IOException("connection reset")),
                new CancellationException(),
                new IllegalStateException("unexpected"))) {
            assertThat(failed(cause).resultUnknown()).as(cause.toString()).isTrue();
        }
    }

    @Test
    void anAnsweredOrNeverSentRequestHasAKnownResult() {
        for (Throwable cause : List.of(
                new TransientAiException("HTTP 503"),
                new NonTransientAiException("HTTP 401"),
                new ResourceAccessException("refused", new ConnectException("refused")),
                new ResourceAccessException("connect", new HttpConnectTimeoutException("connect timed out")),
                new RestClientException("body", new HttpMessageNotReadableException(
                        "unreadable", new MockHttpInputMessage(new byte[0]))),
                CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("test")))) {
            assertThat(failed(cause).resultUnknown()).as(cause.toString()).isFalse();
        }
        assertThat(new Generated("text", CiSummarySource.LLM, "success", null).resultUnknown()).isFalse();
    }

    private static Generated failed(Throwable cause) {
        return new Generated("text", CiSummarySource.FALLBACK, "fallback", new AiProviderUnavailableException(1, cause));
    }
}
