package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.core.JsonParseException;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

@DisplayName("Which provider failures are retried")
class TransientFailureClassificationTest {

    @Test
    void timeoutsAndConnectionFailuresAreTransient() {
        assertThat(AiChatGateway.isTransient(
                new ResourceAccessException("I/O error", new HttpTimeoutException("timed out")))).isTrue();
        // JdkClientHttpRequestFactory can surface its read timeout as a bare CancellationException.
        assertThat(AiChatGateway.isTransient(new CancellationException())).isTrue();
    }

    @Test
    void transportFailuresWhileReadingTheBodyAreTransient() {
        // RestClient wraps body-read failures: provider stalled or dropped mid-response.
        assertThat(AiChatGateway.isTransient(new RestClientException("Error while extracting response",
                new SocketTimeoutException("Read timed out")))).isTrue();
        assertThat(AiChatGateway.isTransient(new RestClientException("Error while extracting response",
                new IOException("closed")))).isTrue();
        assertThat(AiChatGateway.isTransient(new RestClientException("Error while extracting response",
                new CancellationException()))).isTrue();
    }

    @Test
    void malformedProviderPayloadIsNotRetried() {
        JsonParseException parse = new JsonParseException(null, "Unexpected end-of-input");
        assertThat(AiChatGateway.isTransient(new RestClientException("Error while extracting response",
                new HttpMessageNotReadableException("JSON parse error", parse, null)))).isFalse();
        assertThat(AiChatGateway.isTransient(new RestClientException("Error while extracting response", parse)))
                .isFalse();
    }

    @Test
    void quotaExhaustionIsDistinguishedFromRateLimiting() {
        assertThat(quota("{\"error\":{\"type\":\"insufficient_quota\",\"code\":\"insufficient_quota\"}}"))
                .isTrue();
        assertThat(quota("{\"error\":{\"type\":\"insufficient_quota\",\"code\":null}}")).isTrue();
        assertThat(quota("{\"error\":{\"type\":\"requests\",\"code\":\"rate_limit_exceeded\"}}")).isFalse();
        assertThat(quota("<html>Too Many Requests</html>")).isFalse();
        assertThat(quota("")).isFalse();
        // Bodies over the read cap arrive truncated and fall back to an ordinary, retryable 429.
        String huge = "{\"error\":{\"message\":\"" + "x".repeat(ProviderResponseErrorHandler.MAX_ERROR_BODY_BYTES)
                + "\",\"code\":\"insufficient_quota\"}}";
        byte[] truncated = Arrays.copyOf(huge.getBytes(StandardCharsets.UTF_8),
                ProviderResponseErrorHandler.MAX_ERROR_BODY_BYTES);
        assertThat(ProviderResponseErrorHandler.isQuotaExhausted(truncated)).isFalse();
    }

    @Test
    void quotaExhaustionIsNonTransientAndOmitsTheBody() {
        RuntimeException quota = new ProviderResponseErrorHandler.NonTransientProviderException(429,
                ProviderResponseErrorHandler.INSUFFICIENT_QUOTA);

        assertThat(AiChatGateway.isTransient(quota)).isFalse();
        assertThat(quota.getMessage()).isEqualTo("AI provider responded with HTTP 429 (insufficient_quota)");
    }

    @Test
    void retriesOnlyRetryableHttpStatuses() {
        for (int status : new int[] {408, 429, 500, 502, 503, 504}) {
            assertThat(AiChatGateway.isTransient(ProviderResponseErrorHandler.classify(HttpStatusCode.valueOf(status))))
                    .as("HTTP %d", status).isTrue();
        }
        for (int status : new int[] {400, 401, 403, 404, 422}) {
            assertThat(AiChatGateway.isTransient(ProviderResponseErrorHandler.classify(HttpStatusCode.valueOf(status))))
                    .as("HTTP %d", status).isFalse();
        }
    }

    @Test
    void unexpectedFailuresAreNotRetried() {
        assertThat(AiChatGateway.isTransient(new IllegalStateException("empty completion"))).isFalse();
    }

    @Test
    void unsupportedResponseFormatClassifiedForOpenAiAndGeminiOn400And422WithoutBodyLeak() {
        ProviderResponseErrorHandler handler = new ProviderResponseErrorHandler();
        URI uri = URI.create("https://api.example.test/v1/chat/completions");
        String canary = "UPSTREAM-BODY-CANARY-400";

        String openAiBody = "{\"error\":{\"message\":\"Invalid parameter 'response_format' of type 'json_schema' "
                + "is not supported " + canary + "\",\"type\":\"invalid_request_error\",\"param\":\"response_format\","
                + "\"code\":\"invalid_request_error\"}}";
        String geminiArrayBody = "[{\"error\":{\"code\":400,\"message\":\"Unknown name \\\"response_format\\\" "
                + canary + "\",\"status\":\"INVALID_ARGUMENT\"}}]";
        String strictSchemaBody = "{\"error\":{\"message\":\"strict mode for schema is unsupported " + canary
                + "\",\"type\":\"invalid_request_error\"}}";

        for (int code : new int[] { 400, 422 }) {
            for (String body : new String[] { openAiBody, geminiArrayBody, strictSchemaBody }) {
                MockClientHttpResponse response = new MockClientHttpResponse(
                        body.getBytes(StandardCharsets.UTF_8), HttpStatus.valueOf(code));
                assertThatThrownBy(() -> handler.handleError(uri, HttpMethod.POST, response))
                        .isInstanceOfSatisfying(ProviderResponseErrorHandler.NonTransientProviderException.class, ex -> {
                            assertThat(ex.status()).isEqualTo(code);
                            assertThat(ex.reason()).isEqualTo(ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);
                            assertThat(ex.getMessage()).isEqualTo(
                                    "AI provider responded with HTTP " + code + " (unsupported_response_format)");
                            assertThat(ex.getMessage()).doesNotContain(canary);
                            assertThat(AiChatGateway.isTransient(ex)).isFalse();
                        });
            }
        }
    }

    @Test
    void unrelated400MalformedAndOversizedBodiesAreNotClassifiedAsUnsupportedResponseFormat() {
        assertThat(unsupported("{\"error\":{\"code\":\"context_length_exceeded\",\"message\":\"too long\"}}"))
                .isFalse();
        assertThat(unsupported("{\"error\":{\"code\":\"max_tokens\",\"message\":\"max_tokens exceeded\"}}")).isFalse();
        assertThat(unsupported("{\"error\":{\"code\":\"rate_limit_exceeded\",\"message\":\"slow down\"}}")).isFalse();
        assertThat(unsupported("{\"error\":{\"code\":\"insufficient_quota\",\"message\":\"no credit\"}}")).isFalse();
        assertThat(unsupported("{\"error\":{\"code\":\"invalid_api_key\",\"message\":\"bad key\"}}")).isFalse();
        assertThat(unsupported("{\"error\":{\"code\":\"model_not_found\",\"message\":\"missing model\"}}")).isFalse();
        assertThat(unsupported("{\"error\":{\"message\":\"'messages' is required\"}}")).isFalse();
        assertThat(unsupported("{\"error\":{\"message\":\"Please read the strict schema docs\"}}")).isFalse();
        assertThat(unsupported("<html>Bad Request response_format</html>")).isFalse();
        assertThat(unsupported("")).isFalse();

        // Bodies past MAX_ERROR_BODY_BYTES truncate into invalid JSON and fail closed.
        String huge = "{\"error\":{\"message\":\"" + "x".repeat(ProviderResponseErrorHandler.MAX_ERROR_BODY_BYTES)
                + "\",\"param\":\"response_format\"}}";
        byte[] truncated = Arrays.copyOf(huge.getBytes(StandardCharsets.UTF_8),
                ProviderResponseErrorHandler.MAX_ERROR_BODY_BYTES);
        assertThat(ProviderResponseErrorHandler.isUnsupportedResponseFormat(truncated)).isFalse();

        // Non-400/422 statuses keep existing behavior even if body mentions response_format.
        ProviderResponseErrorHandler handler = new ProviderResponseErrorHandler();
        URI uri = URI.create("https://api.example.test/v1/chat/completions");
        byte[] formatBody = "{\"error\":{\"param\":\"response_format\",\"message\":\"unsupported\"}}"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> handler.handleError(uri, HttpMethod.POST,
                new MockClientHttpResponse(formatBody, HttpStatus.UNAUTHORIZED)))
                .isInstanceOfSatisfying(ProviderResponseErrorHandler.NonTransientProviderException.class, ex -> {
                    assertThat(ex.status()).isEqualTo(401);
                    assertThat(ex.reason()).isNull();
                });
        assertThatThrownBy(() -> handler.handleError(uri, HttpMethod.POST,
                new MockClientHttpResponse(formatBody, HttpStatus.INTERNAL_SERVER_ERROR)))
                .isInstanceOf(ProviderResponseErrorHandler.TransientProviderException.class);
        assertThatThrownBy(() -> handler.handleError(uri, HttpMethod.POST,
                new MockClientHttpResponse(
                        "{\"error\":{\"code\":\"context_length_exceeded\"}}".getBytes(StandardCharsets.UTF_8),
                        HttpStatus.BAD_REQUEST)))
                .isInstanceOfSatisfying(ProviderResponseErrorHandler.NonTransientProviderException.class, ex -> {
                    assertThat(ex.status()).isEqualTo(400);
                    assertThat(ex.reason()).isNull();
                });
    }

    @Test
    void handleErrorStopsReadingStreamAtMaxErrorBodyBytes() {
        byte[] payload = ("{\"error\":{\"message\":\"" + "x".repeat(32 * 1024)
                + "\",\"param\":\"response_format\"}}").getBytes(StandardCharsets.UTF_8);
        AtomicInteger bytesRead = new AtomicInteger();
        InputStream counting = new FilterInputStream(new ByteArrayInputStream(payload)) {
            @Override
            public int read() throws IOException {
                int b = super.read();
                if (b >= 0) {
                    bytesRead.incrementAndGet();
                }
                return b;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    bytesRead.addAndGet(n);
                }
                return n;
            }
        };

        ProviderResponseErrorHandler handler = new ProviderResponseErrorHandler();
        URI uri = URI.create("https://api.example.test/v1/chat/completions");
        assertThatThrownBy(() -> handler.handleError(uri, HttpMethod.POST,
                new MockClientHttpResponse(counting, HttpStatus.BAD_REQUEST)))
                .isInstanceOfSatisfying(ProviderResponseErrorHandler.NonTransientProviderException.class, ex -> {
                    assertThat(ex.status()).isEqualTo(400);
                    assertThat(ex.reason()).isNull();
                });
        assertThat(bytesRead.get()).isPositive()
                .isLessThanOrEqualTo(ProviderResponseErrorHandler.MAX_ERROR_BODY_BYTES + 1);
    }

    @Test
    void classifiesResponseSchemaPrefixAndRejectsExplicitUnrelatedParams() {
        assertThat(unsupported("{\"error\":{\"param\":\"response_schema.properties\",\"message\":\"bad field\"}}"))
                .isTrue();
        assertThat(unsupported("{\"error\":{\"param\":\"response_schema\",\"message\":\"unsupported\"}}")).isTrue();
        assertThat(unsupported("{\"error\":{\"param\":\"response_format.json_schema\",\"message\":\"invalid\"}}"))
                .isTrue();
        // Exclusions still run before isResponseFormatParam (fail-closed).
        assertThat(unsupported("{\"error\":{\"code\":\"context_length_exceeded\",\"param\":\"response_format\"}}"))
                .isFalse();

        for (String unrelated : new String[] {
                "messages", "messages[0].content", "messages.0", "prompt", "max_tokens",
                "max_completion_tokens", "temperature", "top_p", "model", "seed", "tools", "tools[0]", "input" }) {
            String body = "{\"error\":{\"param\":\"" + unrelated
                    + "\",\"message\":\"response_format invalid\"}}";
            assertThat(unsupported(body)).as("param=%s", unrelated).isFalse();
        }
    }

    @Test
    void isNonTransientAiFailureWalksCauseChainWithCycleGuard() {
        RuntimeException direct = new ProviderResponseErrorHandler.NonTransientProviderException(400, null);
        assertThat(AiChatGateway.isNonTransientAiFailure(direct)).isTrue();
        assertThat(AiChatGateway.isNonTransientAiFailure(new RuntimeException("outer", direct))).isTrue();
        assertThat(AiChatGateway.isNonTransientAiFailure(null)).isFalse();
        assertThat(AiChatGateway.isNonTransientAiFailure(
                new ProviderResponseErrorHandler.TransientProviderException(503))).isFalse();

        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertThat(AiChatGateway.isNonTransientAiFailure(a)).isFalse();
    }

    private static boolean quota(String body) {
        return ProviderResponseErrorHandler.isQuotaExhausted(body.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean unsupported(String body) {
        return ProviderResponseErrorHandler.isUnsupportedResponseFormat(body.getBytes(StandardCharsets.UTF_8));
    }
}
