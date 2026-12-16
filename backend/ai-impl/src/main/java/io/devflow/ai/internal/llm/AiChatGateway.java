package io.devflow.ai.internal.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;

/**
 * The only path from AI features to the LLM (T-030). Every call goes through the shared
 * {@link ChatClient} and gets the same guards: prompt length limit, Resilience4j retry (transient
 * failures only) around a circuit breaker, and request/latency/token metrics.
 *
 * <p>Structured calls ({@link #completeEntity}) use Spring AI's {@code BeanOutputConverter}. An answer
 * that does not convert or fails the caller's validation is reported as {@link AiMalformedOutputException}:
 * the provider did answer, so it neither trips the circuit breaker nor triggers a transport retry; the
 * feature decides whether to ask again.
 *
 * <p>Prompts and answers are never logged: they can contain user content, CI logs or secrets.
 */
@Service
public class AiChatGateway {

    static final String PROMPT_EMPTY = "AI_PROMPT_EMPTY";
    static final String PROMPT_TOO_LARGE = "AI_PROMPT_TOO_LARGE";
    private static final int MAX_CAUSE_DEPTH = 10;

    private static final Logger log = LoggerFactory.getLogger(AiChatGateway.class);

    private final ChatClient chatClient;
    private final AiResilience resilience;
    private final AiMetrics metrics;
    private final AiProperties properties;
    private final AiProviderInfo providerInfo;

    public AiChatGateway(ChatClient chatClient, AiResilience resilience, AiMetrics metrics,
            AiProperties properties, AiProviderInfo providerInfo) {
        this.chatClient = chatClient;
        this.resilience = resilience;
        this.metrics = metrics;
        this.properties = properties;
        this.providerInfo = providerInfo;
    }

    /**
     * @param systemPrompt instructions; may be {@code null}
     * @param userPrompt   the content to answer; required
     * @throws AiPromptRejectedException     prompt empty or over {@code devflow.ai.chat.max-prompt-chars}
     * @throws AiProviderUnavailableException provider failed after retries, or the circuit is open
     */
    public AiCompletion complete(AiFeature feature, String systemPrompt, String userPrompt) {
        Attempt<String> attempt = execute(feature, systemPrompt, userPrompt, null,
                request -> {
                    ChatResponse response = request.call().chatResponse();
                    requireAnswer(response);
                    return new Attempt<>(response, response.getResult().getOutput().getText());
                },
                UnaryOperator.identity());
        return new AiCompletion(attempt.value(), attempt.model(), attempt.promptTokens(), attempt.completionTokens());
    }

    /**
     * Plain-text call whose answer the feature checks. Unlike {@link #complete}, an empty or blank answer
     * is unusable output, not a provider failure: like a {@code validator} rejection it surfaces as
     * {@link AiMalformedOutputException}, outside the circuit breaker and without a transport retry.
     *
     * @param maxTokens completion-token cap for this call; {@code null} keeps {@code devflow.ai.chat.max-tokens}
     * @param validator checks and normalizes the non-blank answer; throws {@link AiMalformedOutputException}
     *                  to reject it
     * @throws AiMalformedOutputException    the answer was empty or failed validation
     * @throws AiPromptRejectedException     prompt empty or too large
     * @throws AiProviderUnavailableException provider failed after retries, or the circuit is open
     */
    public AiCompletion completeText(AiFeature feature, String systemPrompt, String userPrompt, Integer maxTokens,
            UnaryOperator<String> validator) {
        Objects.requireNonNull(validator, "validator");
        Attempt<String> attempt = execute(feature, systemPrompt, userPrompt, maxTokens,
                request -> {
                    ChatResponse response = request.call().chatResponse();
                    String text = response == null || response.getResult() == null
                            || response.getResult().getOutput() == null
                            ? null : response.getResult().getOutput().getText();
                    return new Attempt<>(response, text);
                },
                text -> {
                    if (!StringUtils.hasText(text)) {
                        throw new AiMalformedOutputException("answer empty");
                    }
                    return validator.apply(text);
                });
        return new AiCompletion(attempt.value(), attempt.model(), attempt.promptTokens(), attempt.completionTokens());
    }

    private static final Map<Class<?>, Integer> STRUCTURED_FORMAT_OVERHEAD = new ConcurrentHashMap<>();

    /**
     * Exact character overhead appended to the system prompt by {@link #completeEntity} for {@code type}'s
     * JSON-schema format instructions, so prompt budgeters reserve space before {@code maxPromptChars} validation.
     */
    public static int structuredFormatOverheadChars(Class<?> type) {
        Objects.requireNonNull(type, "type");
        return STRUCTURED_FORMAT_OVERHEAD.computeIfAbsent(type, t -> {
            String format = new QuietBeanOutputConverter<>(t).getFormat();
            return format == null || format.isEmpty() ? 0 : 2 + format.length();
        });
    }

    /**
     * Asks for a JSON answer bound to {@code type} through Spring AI structured output.
     *
     * @param maxTokens completion-token cap for this call; {@code null} keeps {@code devflow.ai.chat.max-tokens}
     * @param validator checks and normalizes the converted value; throws {@link AiMalformedOutputException}
     *                  to reject it
     * @throws AiMalformedOutputException    the answer did not convert to {@code type} or failed validation
     * @throws AiPromptRejectedException     prompt empty or too large
     * @throws AiProviderUnavailableException provider failed after retries, or the circuit is open
     */
    public <T> AiStructuredCompletion<T> completeEntity(AiFeature feature, String systemPrompt, String userPrompt,
            Class<T> type, Integer maxTokens, UnaryOperator<T> validator) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(validator, "validator");
        QuietBeanOutputConverter<T> converter = new QuietBeanOutputConverter<>(type);
        Attempt<T> attempt = execute(feature, systemPrompt, userPrompt, maxTokens,
                request -> {
                    // No requireAnswer here: an empty or blank answer is unusable output, not a provider
                    // failure. It converts to a null entity and is rejected below, outside the breaker.
                    ResponseEntity<ChatResponse, T> answer = request.call().responseEntity(converter);
                    return new Attempt<>(answer.response(), answer.entity());
                },
                value -> {
                    if (value == null) {
                        throw new AiMalformedOutputException(
                                "answer empty or did not match " + type.getSimpleName());
                    }
                    return validator.apply(value);
                });
        return new AiStructuredCompletion<>(attempt.value(), attempt.model(), attempt.promptTokens(),
                attempt.completionTokens());
    }

    /**
     * Asks for a JSON answer bound to {@code type} with JSON-schema format instructions confined to the
     * system message (never appended to the user message) and validated against {@code maxPromptChars}
     * before the provider call (T-073 D4/D8).
     */
    public <T> AiStructuredCompletion<T> completeEntityWithSystemSchema(AiFeature feature, String systemPrompt,
            String userPrompt, Class<T> type, Integer maxTokens, UnaryOperator<T> validator) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(validator, "validator");
        QuietBeanOutputConverter<T> converter = new QuietBeanOutputConverter<>(type);
        String format = converter.getFormat();
        String effectiveSystemPrompt;
        if (format == null || format.isEmpty()) {
            effectiveSystemPrompt = systemPrompt;
        } else if (systemPrompt == null || systemPrompt.isBlank()) {
            effectiveSystemPrompt = format;
        } else {
            effectiveSystemPrompt = systemPrompt + "\n\n" + format;
        }
        Attempt<T> attempt = execute(feature, effectiveSystemPrompt, userPrompt, maxTokens,
                request -> {
                    ChatResponse response = request.call().chatResponse();
                    String text = response == null || response.getResult() == null
                            ? null
                            : response.getResult().getOutput().getText();
                    T entity = StringUtils.hasText(text) ? converter.convert(text) : null;
                    return new Attempt<>(response, entity);
                },
                value -> {
                    if (value == null) {
                        throw new AiMalformedOutputException(
                                "answer empty or did not match " + type.getSimpleName());
                    }
                    return validator.apply(value);
                });
        return new AiStructuredCompletion<>(attempt.value(), attempt.model(), attempt.promptTokens(),
                attempt.completionTokens());
    }

    private <V> Attempt<V> execute(AiFeature feature, String systemPrompt, String userPrompt, Integer maxTokens,
            Function<ChatClient.ChatClientRequestSpec, Attempt<V>> invocation, UnaryOperator<V> accept) {
        Objects.requireNonNull(feature, "feature");
        Timer.Sample sample = metrics.start();
        String result = "error";
        try {
            validate(systemPrompt, userPrompt);
            Supplier<Attempt<V>> call = () -> invocation.apply(request(systemPrompt, userPrompt, maxTokens));
            Supplier<Attempt<V>> guarded = Retry.decorateSupplier(resilience.retry(),
                    CircuitBreaker.decorateSupplier(resilience.circuitBreaker(), call));
            Attempt<V> attempt = guarded.get();
            // Tokens were spent even if the answer is rejected below.
            metrics.tokens(feature, attempt.promptTokens(), attempt.completionTokens());
            Attempt<V> accepted = attempt.withValue(accept.apply(attempt.value()));
            result = "success";
            return accepted;
        } catch (AiPromptRejectedException rejected) {
            result = "rejected";
            throw rejected;
        } catch (AiMalformedOutputException malformed) {
            result = "invalid_output";
            log.warn("AI answer rejected feature={} provider={} model={} reason={}",
                    feature.tag(), providerInfo.provider(), providerInfo.model(), malformed.getMessage());
            throw malformed;
        } catch (CallNotPermittedException open) {
            result = "circuit_open";
            log.warn("AI provider call skipped: circuit open feature={} provider={}",
                    feature.tag(), providerInfo.provider());
            throw unavailable(open);
        } catch (RuntimeException failure) {
            log.error("AI provider call failed feature={} provider={} model={} exceptionType={} httpStatus={} "
                            + "reason={} transient={}",
                    feature.tag(), providerInfo.provider(), providerInfo.model(),
                    failure.getClass().getSimpleName(), httpStatus(failure), reason(failure), isTransient(failure));
            throw unavailable(failure);
        } finally {
            metrics.request(feature, result, sample);
        }
    }

    private ChatClient.ChatClientRequestSpec request(String systemPrompt, String userPrompt, Integer maxTokens) {
        ChatClient.ChatClientRequestSpec request = chatClient.prompt();
        if (StringUtils.hasText(systemPrompt)) {
            request = request.system(systemPrompt);
        }
        if (maxTokens != null) {
            request = request.options(ChatOptions.builder().maxTokens(maxTokens).build());
        }
        return request.user(userPrompt);
    }

    /**
     * Plain-text calls only, inside the circuit breaker: an empty answer counts as a provider failure.
     * Structured calls treat it as malformed output instead (see {@link #completeEntity}).
     */
    private static void requireAnswer(ChatResponse response) {
        if (response == null || response.getResult() == null
                || !StringUtils.hasText(response.getResult().getOutput().getText())) {
            throw new IllegalStateException("AI provider returned an empty completion");
        }
    }

    private void validate(String systemPrompt, String userPrompt) {
        if (!StringUtils.hasText(userPrompt)) {
            throw new AiPromptRejectedException(PROMPT_EMPTY, "The request for the AI assistant is empty.");
        }
        long length = (long) userPrompt.length() + (systemPrompt == null ? 0 : systemPrompt.length());
        if (length > properties.getChat().getMaxPromptChars()) {
            throw new AiPromptRejectedException(PROMPT_TOO_LARGE, "The request is too large for the AI assistant.");
        }
    }

    private AiProviderUnavailableException unavailable(Throwable cause) {
        long retryAfter = Math.max(1, properties.getResilience().getWaitDurationInOpenState().toSeconds());
        return new AiProviderUnavailableException(retryAfter, cause);
    }

    /** One provider answer plus the usage it reported. */
    private final class Attempt<V> {

        private final ChatResponse response;
        private final V value;

        Attempt(ChatResponse response, V value) {
            this.response = response;
            this.value = value;
        }

        V value() {
            return value;
        }

        Attempt<V> withValue(V newValue) {
            return new Attempt<>(response, newValue);
        }

        String model() {
            String model = response == null || response.getMetadata() == null ? null : response.getMetadata().getModel();
            return StringUtils.hasText(model) ? model : providerInfo.model();
        }

        int promptTokens() {
            Usage usage = usage();
            return tokens(usage == null ? null : usage.getPromptTokens());
        }

        int completionTokens() {
            Usage usage = usage();
            return tokens(usage == null ? null : usage.getCompletionTokens());
        }

        // A structured call may come back without a usable response; it is then rejected as malformed.
        private Usage usage() {
            return response == null || response.getMetadata() == null ? null : response.getMetadata().getUsage();
        }
    }

    /**
     * Retry predicate: provider 408/429 (except quota)/5xx, timeouts and connection failures, wherever they
     * sit in the cause chain. Transport failures arrive in several shapes: {@link ResourceAccessException}
     * before the response; a {@code RestClientException} wrapping the {@link IOException} when the provider
     * stalls or drops mid-body; or a bare {@link CancellationException}, because
     * {@code JdkClientHttpRequestFactory} enforces its timeout by cancelling the response future.
     * A response that arrived but does not parse is not retried: the same request would likely fail again.
     */
    static boolean isTransient(Throwable failure) {
        Throwable current = failure;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH; depth++) {
            // Checked first: Jackson parse errors are IOExceptions too.
            if (current instanceof HttpMessageConversionException || current instanceof JsonProcessingException
                    || current instanceof NonTransientAiException) {
                return false;
            }
            if (current instanceof TransientAiException || current instanceof ResourceAccessException
                    || current instanceof CancellationException || current instanceof IOException) {
                return true;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return false;
    }

    private static Object httpStatus(Throwable failure) {
        if (failure instanceof ProviderResponseErrorHandler.TransientProviderException transientFailure) {
            return transientFailure.status();
        }
        if (failure instanceof ProviderResponseErrorHandler.NonTransientProviderException rejected) {
            return rejected.status();
        }
        return "n/a";
    }

    private static String reason(Throwable failure) {
        if (failure instanceof ProviderResponseErrorHandler.NonTransientProviderException rejected
                && rejected.reason() != null) {
            return rejected.reason();
        }
        return "n/a";
    }

    private static int tokens(Integer value) {
        return value == null ? 0 : Math.max(0, value);
    }
}
