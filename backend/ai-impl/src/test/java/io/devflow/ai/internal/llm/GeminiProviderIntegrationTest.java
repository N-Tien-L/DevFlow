package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.internal.TestAiApplication;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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

    @Autowired
    private AiResilience resilience;

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry registry) {
        // Trailing slash on purpose: the base URL and path must still join with a single slash.
        registry.add("devflow.ai.gemini.base-url", () -> PROVIDER.baseUrl() + "/");
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.stop();
    }

    @BeforeEach
    void resetProvider() {
        PROVIDER.reset();
        resilience.circuitBreaker().reset();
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

    @Test
    void sendsNativeJsonSchemaWithoutDollarSchemaAndFallsBackOnGeminiArray400() throws Exception {
        String proposalJson = "{\"subtasks\":[{\"title\":\"T1\",\"description\":\"D1\",\"checklist\":[\"C1\"]}]}";
        PROVIDER.respondStatusesInSequence(List.of(
                new OpenAiStubServer.ScriptedResponse(200, OpenAiStubServer.completionWithContent(proposalJson)),
                new OpenAiStubServer.ScriptedResponse(400,
                        "[{\"error\":{\"code\":400,\"message\":\"Unknown name \\\"response_format\\\"\","
                                + "\"status\":\"INVALID_ARGUMENT\"}}]"),
                new OpenAiStubServer.ScriptedResponse(200, OpenAiStubServer.completionWithContent(proposalJson))));

        gateway.completeEntity(AiFeature.TASK_BREAKDOWN, "sys", "req", TaskBreakdownProposal.class, 1200, v -> v);
        JsonNode nativeBody = objectMapper.readTree(PROVIDER.requests().get(0).body());
        assertThat(nativeBody.path("model").asText()).isEqualTo("gemini-test-model");
        assertThat(nativeBody.path("temperature").doubleValue()).isEqualTo(0.1);
        assertThat(nativeBody.path("response_format").path("type").asText()).isEqualTo("json_schema");
        assertThat(nativeBody.path("response_format").path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(nativeBody.path("response_format").path("json_schema").path("schema").has("$schema")).isFalse();
        assertThat(nativeBody.path("messages").get(1).path("content").asText()).isEqualTo("req");

        AiStructuredCompletion<TaskBreakdownProposal> fallback = gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "sys", "req", TaskBreakdownProposal.class, 1200, 0.0, v -> v, null);
        assertThat(fallback.entity().subtasks()).hasSize(1);
        assertThat(PROVIDER.requests()).hasSize(3);
        JsonNode retryBody = objectMapper.readTree(PROVIDER.requests().get(2).body());
        assertThat(retryBody.path("temperature").doubleValue()).isEqualTo(0.0);
        assertThat(retryBody.has("response_format") && !retryBody.path("response_format").isNull()).isFalse();
        assertThat(retryBody.path("messages").get(1).path("content").asText()).contains("JSON");
    }
}
