package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.TestAiApplication;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * {@code AI_PROVIDER=gemini} sends requests to Gemini's OpenAI-compatible path with the Gemini key and
 * model, never the OpenAI ones. Uses a local stub; never contacts Google.
 */
@SpringBootTest(classes = TestAiApplication.class, properties = {
        "devflow.ai.provider=gemini",
        "devflow.ai.gemini.api-key=gemini-test-not-real",
        "devflow.ai.gemini.model=gemini-test-model",
        "devflow.ai.openai.api-key=sk-openai-must-not-be-sent",
        "devflow.ai.openai.model=gpt-must-not-be-sent"
})
@DisplayName("Gemini ChatModel (OpenAI-compatible endpoint) against a local provider stub")
class GeminiProviderIntegrationTest {

    private static final OpenAiStubServer PROVIDER = new OpenAiStubServer();

    @Autowired
    private ChatModel chatModel;

    @Autowired
    private AiChatGateway gateway;

    @Autowired
    private AiProviderHealthIndicator healthIndicator;

    @Autowired
    private ObjectMapper objectMapper;

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry registry) {
        // Trailing slash on purpose: the base URL and path must still join with a single slash.
        registry.add("devflow.ai.gemini.base-url", () -> PROVIDER.baseUrl() + "/");
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop();
    }

    @Test
    void callsGeminiCompatibilityPathWithGeminiKeyAndModel() throws Exception {
        assertThat(chatModel).isInstanceOf(OpenAiChatModel.class);

        AiCompletion completion = gateway.complete(AiFeature.CI_SUMMARY, "Summarize the failure.", "Build failed.");

        assertThat(completion.text()).isEqualTo(OpenAiStubServer.COMPLETION_TEXT);
        assertThat(PROVIDER.requests()).hasSize(1);
        OpenAiStubServer.RecordedRequest request = PROVIDER.requests().get(0);
        assertThat(request.path()).isEqualTo("/v1beta/openai/chat/completions");
        assertThat(request.authorization()).isEqualTo("Bearer gemini-test-not-real");
        assertThat(objectMapper.readTree(request.body()).path("model").asText()).isEqualTo("gemini-test-model");
        assertThat(healthIndicator.health().getDetails())
                .containsEntry("provider", AiProviderInfo.GEMINI)
                .containsEntry("model", "gemini-test-model");
    }
}
