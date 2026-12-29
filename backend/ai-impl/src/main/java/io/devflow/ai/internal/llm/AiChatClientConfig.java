package io.devflow.ai.internal.llm;

import io.devflow.ai.internal.config.AiProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.http.HttpClient;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.web.client.RestClient;

/**
 * Wires the single shared {@link ChatClient} (T-030). Exactly one {@link ChatModel} bean exists: the
 * provider selected by {@code AI_PROVIDER} (OpenAI, or Gemini through its OpenAI-compatible endpoint) when
 * its API key is configured, otherwise {@link DeterministicChatModel}.
 *
 * <p>The provider model is built here instead of by Spring AI's auto-config (disabled with
 * {@code spring.ai.model.chat=none}) so that: HTTP calls get explicit connect/read timeouts; Spring AI's
 * built-in retry (10 attempts, logs response bodies) is replaced by one Resilience4j retry + circuit
 * breaker in {@link AiChatGateway}; and error messages never carry provider response bodies.
 */
@Configuration
public class AiChatClientConfig {

    static final String RESILIENCE_NAME = "aiChat";

    private static final Logger log = LoggerFactory.getLogger(AiChatClientConfig.class);
    private static final RetryTemplate NO_RETRY = RetryTemplate.builder().maxAttempts(1).build();

    @Bean
    AiProviderInfo aiProviderInfo(AiProperties properties) {
        AiProviderInfo info = AiProviderInfo.resolve(properties);
        if (info.isDeterministic() && properties.isRequireProvider()) {
            // Never include the key: only which setting is wrong.
            throw new IllegalStateException("AI_REQUIRE_PROVIDER=true but the chat provider is unusable (AI_PROVIDER="
                    + properties.getProvider().name().toLowerCase(Locale.ROOT) + ", reason="
                    + info.fallbackReason() + "). Set AI_PROVIDER to gemini or openai and its API key.");
        }
        if (info.isDeterministic()) {
            log.warn("AI chat provider: deterministic fallback (reason={}). Set AI_PROVIDER=gemini|openai and that "
                    + "provider's API key to enable the LLM.", info.fallbackReason());
        } else {
            log.info("AI chat provider: {} model={}", info.provider(), info.model());
        }
        return info;
    }

    @Bean
    ChatModel devflowChatModel(AiProperties properties, AiProviderInfo info,
            ObjectProvider<RestClient.Builder> restClientBuilder,
            ObjectProvider<ObservationRegistry> observationRegistry,
            ObjectProvider<DeterministicResponder> deterministicResponders) {
        if (info.isDeterministic()) {
            return new DeterministicChatModel(deterministicResponders.orderedStream().toList());
        }
        AiProperties.ProviderEndpoint endpoint = properties.endpoint(properties.getProvider());
        OpenAiApi api = OpenAiApi.builder()
                .baseUrl(trimTrailingSlash(endpoint.getBaseUrl()))
                .completionsPath(leadingSlash(endpoint.getCompletionsPath()))
                .apiKey(endpoint.getApiKey())
                .restClientBuilder(restClientBuilder.getIfAvailable(RestClient::builder)
                        .requestFactory(requestFactory(endpoint)))
                .responseErrorHandler(new ProviderResponseErrorHandler())
                .build();
        OpenAiChatOptions options = OpenAiChatOptions.builder()
                .model(info.model())
                .maxTokens(properties.getChat().getMaxTokens())
                .temperature(properties.getChat().getTemperature())
                .build();
        return OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(options)
                .retryTemplate(NO_RETRY)
                .observationRegistry(observationRegistry.getIfAvailable(() -> ObservationRegistry.NOOP))
                .build();
    }

    @Bean
    ChatClient devflowChatClient(ChatModel chatModel, ObjectProvider<ChatClient.Builder> builder) {
        return builder.getIfAvailable(() -> ChatClient.builder(chatModel)).build();
    }

    @Bean
    AiResilience aiResilience(AiProperties properties, ObjectProvider<RetryRegistry> retryRegistry,
            ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistry) {
        AiProperties.Resilience settings = properties.getResilience();
        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(settings.getMaxAttempts())
                .intervalFunction(IntervalFunction.ofExponentialBackoff(
                        settings.getInitialBackoff(), settings.getBackoffMultiplier()))
                .retryOnException(failure -> AiChatGateway.isTransient(failure)
                        && AiCallBudget.permitsRetryAfter(failure))
                .build();
        CircuitBreakerConfig circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowSize(settings.getSlidingWindowSize())
                .minimumNumberOfCalls(settings.getMinimumNumberOfCalls())
                .failureRateThreshold(settings.getFailureRateThreshold())
                .waitDurationInOpenState(settings.getWaitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(settings.getPermittedNumberOfCallsInHalfOpenState())
                // A rejected request (bad prompt, auth, unsupported response_format) is not a provider outage.
                .ignoreException(AiChatGateway::isNonTransientAiFailure)
                .build();
        // Registered in the shared registries so resilience4j_* metrics are exported.
        Retry retry = retryRegistry.getIfAvailable(RetryRegistry::ofDefaults).retry(RESILIENCE_NAME, retryConfig);
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.getIfAvailable(CircuitBreakerRegistry::ofDefaults)
                .circuitBreaker(RESILIENCE_NAME, circuitBreakerConfig);
        return new AiResilience(retry, circuitBreaker);
    }

    private static JdkClientHttpRequestFactory requestFactory(AiProperties.ProviderEndpoint endpoint) {
        HttpClient.Builder client = HttpClient.newBuilder().connectTimeout(endpoint.getConnectTimeout());
        // Without TLS the JDK offers HTTP/2 with an Upgrade header, and some servers then lose the request body.
        if (endpoint.getBaseUrl().trim().toLowerCase(Locale.ROOT).startsWith("http://")) {
            client.version(HttpClient.Version.HTTP_1_1);
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client.build());
        factory.setReadTimeout(endpoint.getReadTimeout());
        return factory;
    }

    /** Base URL and path are joined as-is, so normalise the slash between them. */
    static String trimTrailingSlash(String baseUrl) {
        String trimmed = baseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    static String leadingSlash(String path) {
        String trimmed = path.trim();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }
}
