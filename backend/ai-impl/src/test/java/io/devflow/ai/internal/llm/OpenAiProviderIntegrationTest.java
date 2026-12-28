package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Acceptance criteria 1 and 3: with a key, the shared ChatClient calls the (stubbed) OpenAI API with the
 * model from configuration; timeouts, retry and circuit breaker bound every failure, which surfaces as
 * an RFC 7807 503 without provider details. Never contacts the real OpenAI API.
 */
@SpringBootTest(classes = TestAiApplication.class, properties = {
        "devflow.ai.provider=openai",
        "devflow.ai.openai.model=gpt-test-model",
        "devflow.ai.chat.max-tokens=256",
        "devflow.ai.openai.api-key=sk-test-not-real",
        "devflow.ai.openai.read-timeout=1s",
        "devflow.ai.resilience.max-attempts=3",
        "devflow.ai.resilience.initial-backoff=10ms",
        "devflow.ai.resilience.sliding-window-size=4",
        "devflow.ai.resilience.minimum-number-of-calls=4",
        "devflow.ai.resilience.failure-rate-threshold=50",
        "devflow.ai.resilience.wait-duration-in-open-state=60s"
})
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("OpenAI ChatModel against a local provider stub")
class OpenAiProviderIntegrationTest {

    private static final OpenAiStubServer PROVIDER = new OpenAiStubServer();
    private static final String PROMPT_CANARY = "PROMPT-CANARY-7731";
    private static final long SLOW_PROVIDER_DELAY_MS = 10_000;

    @Autowired
    private ChatModel chatModel;

    @Autowired
    private AiChatGateway gateway;

    @Autowired
    private AiResilience resilience;

    @Autowired
    private AiProviderHealthIndicator healthIndicator;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AiProperties aiProperties;

    @DynamicPropertySource
    static void providerUrl(DynamicPropertyRegistry registry) {
        registry.add("devflow.ai.openai.base-url", PROVIDER::baseUrl);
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
    void doesNotOfferHttp2OnAPlainConnection() {
        // Some servers with the OpenAI API lose the body of a request that offers the upgrade and answer 400.
        gateway.complete(AiFeature.CI_SUMMARY, "Summarize the failure.", PROMPT_CANARY);

        assertThat(PROVIDER.requests()).hasSize(1);
        assertThat(PROVIDER.upgradeHeader()).isNull();
    }

    @Test
    void callsOpenAiWithModelFromConfiguration() throws Exception {
        assertThat(chatModel).isInstanceOf(OpenAiChatModel.class);

        AiCompletion completion = gateway.complete(AiFeature.CI_SUMMARY, "Summarize the failure.", PROMPT_CANARY);

        assertThat(completion.text()).isEqualTo(OpenAiStubServer.COMPLETION_TEXT);
        assertThat(completion.promptTokens()).isEqualTo(42);
        assertThat(completion.completionTokens()).isEqualTo(7);
        assertThat(PROVIDER.requests()).hasSize(1);
        OpenAiStubServer.RecordedRequest request = PROVIDER.requests().get(0);
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.authorization()).isEqualTo("Bearer sk-test-not-real");
        JsonNode body = objectMapper.readTree(request.body());
        assertThat(body.path("model").asText()).isEqualTo("gpt-test-model");
        assertThat(body.path("max_tokens").asInt()).isEqualTo(256);
        assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("system");
        assertThat(body.path("messages").get(1).path("content").asText()).isEqualTo(PROMPT_CANARY);
        assertThat(meterRegistry.counter("devflow.ai.tokens", "feature", "ci_summary", "type", "completion")
                .count()).isGreaterThanOrEqualTo(7);
    }

    @Test
    void transientProviderErrorIsRetriedThenReturns503WithoutDetails(CapturedOutput output) throws Exception {
        PROVIDER.respond(503, "{\"error\":{\"message\":\"SECRET-PROVIDER-DETAIL\"}}", 0);

        String body = mockMvc.perform(post("/test/ai/complete").contentType(MediaType.TEXT_PLAIN)
                        .content(PROMPT_CANARY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
                .andExpect(jsonPath("$.code").value("AI_PROVIDER_UNAVAILABLE"))
                .andExpect(jsonPath("$.status").value(503))
                .andReturn().getResponse().getContentAsString();

        assertThat(PROVIDER.requests()).hasSize(3);
        assertThat(body).doesNotContain("SECRET-PROVIDER-DETAIL", "503 -", "openai", "sk-test");
        assertThat(output).doesNotContain(PROMPT_CANARY, "SECRET-PROVIDER-DETAIL", "sk-test-not-real");
        assertThat(meterRegistry.counter("devflow.ai.requests", "feature", "qa", "result", "error")
                .count()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void rateLimitIsTreatedAsTransient() {
        PROVIDER.respond(429, "{\"error\":{\"message\":\"Rate limit reached\",\"type\":\"requests\","
                + "\"param\":null,\"code\":\"rate_limit_exceeded\"}}", 0);

        assertThatThrownBy(() -> gateway.complete(AiFeature.PROJECT_QA, null, "question"))
                .isInstanceOf(AiProviderUnavailableException.class);
        assertThat(PROVIDER.requests()).hasSize(3);
    }

    @Test
    void nonTransientProviderErrorIsNotRetried() {
        PROVIDER.respond(401, "{\"error\":{\"message\":\"bad key\"}}", 0);

        assertThatThrownBy(() -> gateway.complete(AiFeature.PROJECT_QA, null, "question"))
                .isInstanceOf(AiProviderUnavailableException.class);
        assertThat(PROVIDER.requests()).hasSize(1);
        assertThat(resilience.circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    void readTimeoutBoundsTheRequest() {
        PROVIDER.respond(200, OpenAiStubServer.SUCCESS_BODY, SLOW_PROVIDER_DELAY_MS);

        long started = System.nanoTime();
        assertThatThrownBy(() -> gateway.complete(AiFeature.PROJECT_QA, null, "question"))
                .isInstanceOf(AiProviderUnavailableException.class);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        // 3 attempts x 1 s read timeout (~3 s) must give up long before one slow response would
        // arrive. Only that ordering is asserted, so slow CI runners cannot make this flaky.
        assertThat(elapsedMs).isLessThan(SLOW_PROVIDER_DELAY_MS);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(PROVIDER.requests()).hasSize(3));
    }

    @Test
    void providerStallingMidBodyIsRetriedThenReturns503() throws Exception {
        PROVIDER.respondThenHang(OpenAiStubServer.SUCCESS_BODY, 40, SLOW_PROVIDER_DELAY_MS);

        long started = System.nanoTime();
        mockMvc.perform(post("/test/ai/complete").contentType(MediaType.TEXT_PLAIN).content("question"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_PROVIDER_UNAVAILABLE"));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;

        assertThat(elapsedMs).isLessThan(SLOW_PROVIDER_DELAY_MS);
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertThat(PROVIDER.requests()).hasSize(3));
    }

    @Test
    void malformedProviderJsonIsNotRetried() throws Exception {
        PROVIDER.respond(200, "{\"id\":\"chatcmpl-test\",\"choices\":[{\"index\":0,", 0);

        mockMvc.perform(post("/test/ai/complete").contentType(MediaType.TEXT_PLAIN).content("question"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_PROVIDER_UNAVAILABLE"));

        assertThat(PROVIDER.requests()).hasSize(1);
    }

    @Test
    void quotaExhaustionIsNotRetriedAndDoesNotOpenCircuit(CapturedOutput output) {
        PROVIDER.respond(429, "{\"error\":{\"message\":\"QUOTA-BODY-CANARY\",\"type\":\"insufficient_quota\","
                + "\"param\":null,\"code\":\"insufficient_quota\"}}", 0);

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> gateway.complete(AiFeature.PROJECT_QA, null, "question"))
                    .isInstanceOf(AiProviderUnavailableException.class);
        }

        assertThat(PROVIDER.requests()).hasSize(5);
        assertThat(resilience.circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(output).contains("reason=insufficient_quota").doesNotContain("QUOTA-BODY-CANARY");
    }

    @Test
    void circuitOpensAfterRepeatedFailuresAndStopsCallingProvider() {
        PROVIDER.respond(500, "{}", 0);

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> gateway.complete(AiFeature.PROJECT_QA, null, "question"))
                    .isInstanceOf(AiProviderUnavailableException.class);
        }
        assertThat(resilience.circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsWhileClosed = PROVIDER.requests().size();

        assertThatThrownBy(() -> gateway.complete(AiFeature.PROJECT_QA, null, "question"))
                .isInstanceOf(AiProviderUnavailableException.class);

        assertThat(PROVIDER.requests()).hasSize(callsWhileClosed);
        assertThat(meterRegistry.counter("devflow.ai.requests", "feature", "qa", "result", "circuit_open")
                .count()).isGreaterThanOrEqualTo(1);
        assertThat(healthIndicator.health().getStatus()).isEqualTo(AiProviderHealthIndicator.DEGRADED);
        assertThat(healthIndicator.health().getDetails()).containsEntry("provider", AiProviderInfo.OPENAI)
                .containsEntry("model", "gpt-test-model");
    }

    @Test
    void sendsPerFeatureModelTemperatureAndNativeJsonSchemaAndLogsResolvedModel(CapturedOutput output)
            throws Exception {
        String prevQaModel = aiProperties.getQa().getModel();
        String prevBreakdownModel = aiProperties.getBreakdown().getModel();
        try {
            aiProperties.getQa().setModel("gpt-qa-override");
            aiProperties.getBreakdown().setModel("gpt-breakdown-override");

            String proposalJson = "{\"subtasks\":[{\"title\":\"T1\",\"description\":\"D1\",\"checklist\":[\"C1\"]}]}";
            PROVIDER.respondStatusesInSequence(List.of(
                    new OpenAiStubServer.ScriptedResponse(200,
                            OpenAiStubServer.completionWithoutModel("CI ok")),
                    new OpenAiStubServer.ScriptedResponse(200,
                            OpenAiStubServer.completionWithoutModel("QA ok")),
                    new OpenAiStubServer.ScriptedResponse(200,
                            OpenAiStubServer.completionWithoutModel(proposalJson)),
                    new OpenAiStubServer.ScriptedResponse(200,
                            OpenAiStubServer.completionWithoutModel(proposalJson)),
                    new OpenAiStubServer.ScriptedResponse(400,
                            "{\"error\":{\"code\":\"context_length_exceeded\",\"message\":\"CTX-CANARY\"}}")));

            AiCompletion ci = gateway.complete(AiFeature.CI_SUMMARY, "sys", "ci log");
            AiCompletion qa = gateway.complete(AiFeature.PROJECT_QA, "sys", "question");
            AiStructuredCompletion<TaskBreakdownProposal> breakdown = gateway.completeEntity(
                    AiFeature.TASK_BREAKDOWN, "sys", "requirement", TaskBreakdownProposal.class, 1500, v -> v);
            gateway.completeEntity(AiFeature.TASK_BREAKDOWN, "sys", "repair", TaskBreakdownProposal.class,
                    1500, 0.0, v -> v, null);

            assertThat(ci.model()).isEqualTo("gpt-test-model");
            assertThat(qa.model()).isEqualTo("gpt-qa-override");
            assertThat(breakdown.model()).isEqualTo("gpt-breakdown-override");

            JsonNode ciBody = objectMapper.readTree(PROVIDER.requests().get(0).body());
            assertThat(ciBody.path("model").asText()).isEqualTo("gpt-test-model");
            assertThat(ciBody.path("temperature").isNumber()).isTrue();
            assertThat(ciBody.path("temperature").doubleValue()).isEqualTo(0.0);

            JsonNode qaBody = objectMapper.readTree(PROVIDER.requests().get(1).body());
            assertThat(qaBody.path("model").asText()).isEqualTo("gpt-qa-override");
            assertThat(qaBody.path("temperature").isNumber()).isTrue();
            assertThat(qaBody.path("temperature").doubleValue()).isEqualTo(0.0);

            JsonNode bdBody = objectMapper.readTree(PROVIDER.requests().get(2).body());
            assertThat(bdBody.path("model").asText()).isEqualTo("gpt-breakdown-override");
            assertThat(bdBody.path("temperature").doubleValue()).isEqualTo(0.1);
            assertThat(bdBody.path("max_tokens").asInt()).isEqualTo(1500);
            JsonNode rf = bdBody.path("response_format");
            assertThat(rf.path("type").asText()).isEqualTo("json_schema");
            assertThat(rf.path("json_schema").path("name").asText()).isEqualTo("task_breakdown_proposal");
            assertThat(rf.path("json_schema").path("strict").asBoolean()).isTrue();
            assertThat(rf.path("json_schema").path("schema").has("$schema")).isFalse();
            assertThat(bdBody.path("messages").get(1).path("content").asText())
                    .isEqualTo("requirement").doesNotContain("JSON Schema");

            JsonNode repairBody = objectMapper.readTree(PROVIDER.requests().get(3).body());
            assertThat(repairBody.path("temperature").isNumber()).isTrue();
            assertThat(repairBody.path("temperature").doubleValue()).isEqualTo(0.0);

            // Unrelated 400 does NOT fall back and logs resolved model without response body.
            assertThatThrownBy(() -> gateway.completeEntity(
                    AiFeature.PROJECT_QA, "sys", "too big", TaskBreakdownProposal.class, 300, v -> v))
                    .isInstanceOf(AiProviderUnavailableException.class);
            assertThat(PROVIDER.requests()).hasSize(5);
            assertThat(output).contains("model=gpt-qa-override").doesNotContain("CTX-CANARY");
        } finally {
            aiProperties.getQa().setModel(prevQaModel);
            aiProperties.getBreakdown().setModel(prevBreakdownModel);
        }
    }

    @Test
    void completeEntityFallsBackOnceToTextFormatOnHttp400UnsupportedResponseFormat(CapturedOutput output)
            throws Exception {
        double fallbacksBefore = meterRegistry.counter(
                "devflow.ai.structured_output.fallbacks", "feature", "breakdown").count();
        double errorsBefore = meterRegistry.counter(
                "devflow.ai.requests", "feature", "breakdown", "result", "error").count();
        String proposalJson = "{\"subtasks\":[{\"title\":\"T1\",\"description\":\"D1\",\"checklist\":[\"C1\"]}]}";
        PROVIDER.respondStatusesInSequence(List.of(
                new OpenAiStubServer.ScriptedResponse(400,
                        "{\"error\":{\"param\":\"response_format\",\"message\":\"unsupported UNSUP-CANARY\"}}"),
                new OpenAiStubServer.ScriptedResponse(200, OpenAiStubServer.completionWithContent(proposalJson))));

        AiStructuredCompletion<TaskBreakdownProposal> result = gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "sys", "requirement", TaskBreakdownProposal.class, 1000, v -> v);

        assertThat(result.entity().subtasks()).hasSize(1);
        assertThat(PROVIDER.requests()).hasSize(2);
        JsonNode first = objectMapper.readTree(PROVIDER.requests().get(0).body());
        JsonNode second = objectMapper.readTree(PROVIDER.requests().get(1).body());
        assertThat(first.path("response_format").path("type").asText()).isEqualTo("json_schema");
        assertThat(second.has("response_format") && !second.path("response_format").isNull()).isFalse();
        assertThat(second.path("messages").get(1).path("content").asText()).contains("JSON");
        assertThat(meterRegistry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count())
                .isEqualTo(fallbacksBefore + 1.0);
        assertThat(meterRegistry.counter("devflow.ai.requests", "feature", "breakdown", "result", "error").count())
                .isEqualTo(errorsBefore);
        assertThat(resilience.circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(output).doesNotContain("UNSUP-CANARY");
    }
}
