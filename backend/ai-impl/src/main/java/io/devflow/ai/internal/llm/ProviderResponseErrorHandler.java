package io.devflow.ai.internal.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Locale;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResponseErrorHandler;

/**
 * Classifies provider HTTP errors for the retry policy without copying the response body into the
 * exception: Spring AI's default handler embeds the body in the message, which can echo prompt
 * fragments into logs. 408, 429 and 5xx are transient; every other 4xx is not.
 *
 * <p>OpenAI also answers an exhausted quota with 429 ({@code error.code/type = insufficient_quota}). That
 * is fixed until billing changes, so it is non-transient: not retried, and ignored by the circuit breaker
 * like other rejected calls. Only that classification is taken from the body; at most
 * {@link #MAX_ERROR_BODY_BYTES} are read and nothing from the body reaches logs or exceptions.
 */
final class ProviderResponseErrorHandler implements ResponseErrorHandler {

    static final String INSUFFICIENT_QUOTA = "insufficient_quota";
    static final String UNSUPPORTED_RESPONSE_FORMAT = "unsupported_response_format";
    static final int MAX_ERROR_BODY_BYTES = 8 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public boolean hasError(ClientHttpResponse response) throws IOException {
        return response.getStatusCode().isError();
    }

    @Override
    public void handleError(URI url, HttpMethod method, ClientHttpResponse response) throws IOException {
        HttpStatusCode status = response.getStatusCode();
        int code = status.value();
        if (code == 429 && isQuotaExhausted(response)) {
            throw new NonTransientProviderException(429, INSUFFICIENT_QUOTA);
        }
        if ((code == 400 || code == 422) && isUnsupportedResponseFormat(response)) {
            throw new NonTransientProviderException(code, UNSUPPORTED_RESPONSE_FORMAT);
        }
        throw classify(status);
    }

    static RuntimeException classify(HttpStatusCode status) {
        int code = status.value();
        if (code == 408 || code == 429 || status.is5xxServerError()) {
            return new TransientProviderException(code);
        }
        return new NonTransientProviderException(code, null);
    }

    static boolean isQuotaExhausted(byte[] errorBody) {
        try {
            JsonNode error = JSON.readTree(errorBody).path("error");
            return INSUFFICIENT_QUOTA.equals(error.path("code").asText(null))
                    || INSUFFICIENT_QUOTA.equals(error.path("type").asText(null));
        } catch (IOException | RuntimeException unreadable) {
            // Truncated at the size cap or not JSON: treat as an ordinary, retryable rate limit.
            return false;
        }
    }

    static boolean isUnsupportedResponseFormat(byte[] errorBody) {
        if (errorBody == null || errorBody.length == 0) {
            return false;
        }
        try {
            JsonNode root = JSON.readTree(errorBody);
            if (root == null) {
                return false;
            }
            if (root.isArray()) {
                for (JsonNode entry : root) {
                    if (isUnsupportedResponseFormatError(entry.path("error"))) {
                        return true;
                    }
                }
                return false;
            }
            return isUnsupportedResponseFormatError(root.path("error"));
        } catch (IOException | RuntimeException unreadable) {
            // Fail closed on truncated, empty, or non-JSON bodies.
            return false;
        }
    }

    private static boolean isUnsupportedResponseFormatError(JsonNode error) {
        if (error == null || !error.isObject()) {
            return false;
        }
        String param = lowerText(error.get("param"));
        String code = lowerText(error.get("code"));
        String type = lowerText(error.get("type"));
        String status = lowerText(error.get("status"));
        String message = lowerText(error.get("message"));
        if (isExcludedErrorCode(code) || isExcludedErrorCode(type) || isExcludedMessage(message)) {
            return false;
        }
        if (isResponseFormatParam(param)) {
            return true;
        }
        if (isUnrelatedParam(param)) {
            return false;
        }
        String text = code.isEmpty() ? message : code + " " + message;
        boolean mentionsFormat = text.contains("response_format")
                || text.contains("json_schema")
                || text.contains("response_schema")
                || text.contains("structured output")
                || text.contains("structured_output")
                || (text.contains("strict") && text.contains("schema"));
        if (!mentionsFormat) {
            return false;
        }
        return "invalid_argument".equals(status)
                || text.contains("unsupported")
                || text.contains("not supported")
                || text.contains("does not support")
                || text.contains("invalid")
                || text.contains("unknown")
                || text.contains("unrecognized")
                || text.contains("not allowed")
                || text.contains("cannot be used")
                || text.contains("not valid")
                || text.contains("not enabled")
                || text.contains("not permitted")
                || text.contains("must be")
                || text.contains("must have")
                || text.contains("requires");
    }

    private static boolean isResponseFormatParam(String param) {
        return "response_format".equals(param)
                || "json_schema".equals(param)
                || "response_schema".equals(param)
                || param.startsWith("response_format.")
                || param.startsWith("json_schema.")
                || param.startsWith("response_schema.");
    }

    private static boolean isUnrelatedParam(String param) {
        if (param.isEmpty()) {
            return false;
        }
        int end = param.length();
        int dot = param.indexOf('.');
        int bracket = param.indexOf('[');
        if (dot >= 0 && dot < end) {
            end = dot;
        }
        if (bracket >= 0 && bracket < end) {
            end = bracket;
        }
        return switch (param.substring(0, end)) {
            case "messages", "prompt", "max_tokens", "max_completion_tokens",
                    "temperature", "top_p", "model", "seed", "tools", "input" -> true;
            default -> false;
        };
    }

    private static boolean isExcludedErrorCode(String value) {
        return "context_length_exceeded".equals(value)
                || "max_tokens".equals(value)
                || "rate_limit".equals(value)
                || "rate_limit_exceeded".equals(value)
                || INSUFFICIENT_QUOTA.equals(value)
                || "invalid_api_key".equals(value)
                || "model_not_found".equals(value);
    }

    private static boolean isExcludedMessage(String message) {
        return message.contains("context_length_exceeded")
                || message.contains("maximum context length")
                || message.contains("max_tokens")
                || message.contains("rate_limit")
                || message.contains("rate limit")
                || message.contains(INSUFFICIENT_QUOTA)
                || message.contains("invalid_api_key")
                || message.contains("model_not_found");
    }

    private static String lowerText(JsonNode node) {
        return node != null && node.isTextual() ? node.asText().trim().toLowerCase(Locale.ROOT) : "";
    }

    private static boolean isQuotaExhausted(ClientHttpResponse response) {
        byte[] body = readBoundedBody(response);
        return body != null && isQuotaExhausted(body);
    }

    private static boolean isUnsupportedResponseFormat(ClientHttpResponse response) {
        byte[] body = readBoundedBody(response);
        return body != null && isUnsupportedResponseFormat(body);
    }

    private static byte[] readBoundedBody(ClientHttpResponse response) {
        try (InputStream body = response.getBody()) {
            return body == null ? null : body.readNBytes(MAX_ERROR_BODY_BYTES);
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** Message carries the status code only. */
    static final class TransientProviderException extends TransientAiException {

        private final int status;

        TransientProviderException(int status) {
            super("AI provider responded with HTTP " + status);
            this.status = status;
        }

        int status() {
            return status;
        }
    }

    /** Message carries the status code and, for known cases, a fixed reason constant. */
    static final class NonTransientProviderException extends NonTransientAiException {

        private final int status;
        private final String reason;

        NonTransientProviderException(int status, String reason) {
            super("AI provider responded with HTTP " + status + (reason == null ? "" : " (" + reason + ")"));
            this.status = status;
            this.reason = reason;
        }

        int status() {
            return status;
        }

        String reason() {
            return reason;
        }
    }
}
