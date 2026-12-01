package io.devflow.ai.internal.llm;

import io.devflow.ai.internal.config.AiProperties;
import java.util.Locale;
import org.springframework.util.StringUtils;

/**
 * Which chat provider backs the shared {@code ChatClient}, resolved once at startup.
 *
 * @param provider       {@code openai}, {@code gemini} or {@code deterministic}
 * @param model          model id sent to the provider (or the fallback's fixed id)
 * @param fallbackReason why the deterministic model was chosen; {@code null} for a real provider
 */
public record AiProviderInfo(String provider, String model, String fallbackReason) {

    public static final String OPENAI = "openai";
    public static final String GEMINI = "gemini";
    public static final String DETERMINISTIC = "deterministic";

    /** {@code AI_PROVIDER=deterministic}: the offline model was selected on purpose. */
    static final String PROVIDER_DISABLED = "provider_disabled";
    static final String API_KEY_MISSING = "api_key_missing";
    static final String MODEL_MISSING = "model_missing";

    public boolean isDeterministic() {
        return DETERMINISTIC.equals(provider);
    }

    /**
     * {@code AI_PROVIDER} picks the provider; a remote provider without an API key or model id falls back
     * to the deterministic model with the matching reason.
     */
    public static AiProviderInfo resolve(AiProperties properties) {
        AiProperties.Provider selected = properties.getProvider();
        AiProperties.ProviderEndpoint endpoint = properties.endpoint(selected);
        if (endpoint == null) {
            return fallback(PROVIDER_DISABLED);
        }
        if (!StringUtils.hasText(endpoint.getApiKey())) {
            return fallback(API_KEY_MISSING);
        }
        if (!StringUtils.hasText(endpoint.getModel())) {
            return fallback(MODEL_MISSING);
        }
        return new AiProviderInfo(selected.name().toLowerCase(Locale.ROOT), endpoint.getModel().trim(), null);
    }

    private static AiProviderInfo fallback(String reason) {
        return new AiProviderInfo(DETERMINISTIC, DeterministicChatModel.MODEL, reason);
    }
}
