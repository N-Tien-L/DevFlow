package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.config.AiProperties;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

@DisplayName("AiProviderInfo: provider selection from AI_PROVIDER and the provider's key and model")
class AiProviderInfoTest {

    @Test
    void defaultsToDeterministicProvider() {
        AiProperties properties = new AiProperties();
        properties.getOpenai().setApiKey("sk-test");
        properties.getGemini().setApiKey("gemini-test");

        AiProviderInfo info = AiProviderInfo.resolve(properties);

        assertThat(info.isDeterministic()).isTrue();
        assertThat(info.model()).isEqualTo(DeterministicChatModel.MODEL);
        assertThat(info.fallbackReason()).isEqualTo(AiProviderInfo.PROVIDER_DISABLED);
    }

    @Test
    void usesOpenAiWithItsOwnModelWhenSelected() {
        AiProperties properties = properties(AiProperties.Provider.OPENAI);
        properties.getOpenai().setApiKey("sk-test");
        properties.getOpenai().setModel(" gpt-4.1-mini ");

        AiProviderInfo info = AiProviderInfo.resolve(properties);

        assertThat(info.provider()).isEqualTo(AiProviderInfo.OPENAI);
        assertThat(info.model()).isEqualTo("gpt-4.1-mini");
        assertThat(info.fallbackReason()).isNull();
    }

    @Test
    void usesGeminiWithItsOwnKeyAndModelWhenSelected() {
        AiProperties properties = properties(AiProperties.Provider.GEMINI);
        properties.getGemini().setApiKey("gemini-test");

        AiProviderInfo info = AiProviderInfo.resolve(properties);

        assertThat(info.provider()).isEqualTo(AiProviderInfo.GEMINI);
        assertThat(info.model()).isEqualTo(new AiProperties().getGemini().getModel());
    }

    @Test
    void providerDefaultsMatchTheirEndpoints() {
        AiProperties defaults = new AiProperties();

        assertThat(defaults.getOpenai().getModel()).isEqualTo("gpt-4o-mini");
        assertThat(defaults.getOpenai().getCompletionsPath()).isEqualTo("/v1/chat/completions");
        assertThat(defaults.getGemini().getBaseUrl()).isEqualTo("https://generativelanguage.googleapis.com");
        assertThat(defaults.getGemini().getCompletionsPath()).isEqualTo("/v1beta/openai/chat/completions");
    }

    @Test
    void keyOfAnotherProviderDoesNotEnableTheSelectedOne() {
        AiProperties properties = properties(AiProperties.Provider.GEMINI);
        properties.getOpenai().setApiKey("sk-test");

        AiProviderInfo info = AiProviderInfo.resolve(properties);

        assertThat(info.isDeterministic()).isTrue();
        assertThat(info.fallbackReason()).isEqualTo(AiProviderInfo.API_KEY_MISSING);
    }

    @Test
    void blankModelSelectsDeterministicFallback() {
        AiProperties properties = properties(AiProperties.Provider.OPENAI);
        properties.getOpenai().setApiKey("sk-test");
        properties.getOpenai().setModel("  ");

        AiProviderInfo info = AiProviderInfo.resolve(properties);

        assertThat(info.isDeterministic()).isTrue();
        assertThat(info.fallbackReason()).isEqualTo(AiProviderInfo.MODEL_MISSING);
    }

    @Test
    void requireProviderFailsStartupWithoutLeakingTheKey() {
        AiProperties properties = properties(AiProperties.Provider.GEMINI);
        properties.setRequireProvider(true);
        properties.getOpenai().setApiKey("sk-secret-canary");

        assertThatThrownBy(() -> new AiChatClientConfig().aiProviderInfo(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AI_PROVIDER=gemini")
                .hasMessageContaining(AiProviderInfo.API_KEY_MISSING)
                .hasMessageNotContaining("sk-secret-canary");
    }

    @Test
    void requireProviderRejectsDeterministicSelection() {
        AiProperties properties = new AiProperties();
        properties.setRequireProvider(true);

        assertThatThrownBy(() -> new AiChatClientConfig().aiProviderInfo(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(AiProviderInfo.PROVIDER_DISABLED);
    }

    @Test
    void requireProviderAcceptsAConfiguredProvider() {
        AiProperties properties = properties(AiProperties.Provider.OPENAI);
        properties.setRequireProvider(true);
        properties.getOpenai().setApiKey("sk-test");

        assertThat(new AiChatClientConfig().aiProviderInfo(properties).provider()).isEqualTo(AiProviderInfo.OPENAI);
    }

    @Test
    void providerBindsCaseInsensitivelyAndRejectsTypos() {
        assertThat(bind("Gemini").getProvider()).isEqualTo(AiProperties.Provider.GEMINI);

        assertThatThrownBy(() -> bind("gemni")).isInstanceOf(BindException.class);
    }

    @Test
    void endpointJoinNormalisesSlashes() {
        assertThat(AiChatClientConfig.trimTrailingSlash(" https://example.test/ ")).isEqualTo("https://example.test");
        assertThat(AiChatClientConfig.leadingSlash("v1beta/openai/chat/completions"))
                .isEqualTo("/v1beta/openai/chat/completions");
    }

    private static AiProperties properties(AiProperties.Provider provider) {
        AiProperties properties = new AiProperties();
        properties.setProvider(provider);
        return properties;
    }

    private static AiProperties bind(String provider) {
        Binder binder = new Binder(new MapConfigurationPropertySource(Map.of("devflow.ai.provider", provider)));
        return binder.bind("devflow.ai", Bindable.ofInstance(new AiProperties())).get();
    }
}
