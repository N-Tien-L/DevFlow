package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("AiChatGateway.completeEntityWithSystemSchema: role isolation and exact maxPromptChars guard")
class AiChatGatewaySystemSchemaTest {

    record SampleSchema(String overview, List<String> items) {}

    @Test
    void placesSchemaOnlyInSystemMessageAndValidatesExactCombinedLength() {
        AtomicReference<Prompt> capturedPrompt = new AtomicReference<>();
        ChatModel stubModel = prompt -> {
            capturedPrompt.set(prompt);
            return new ChatResponse(List.of(new Generation(
                    new AssistantMessage("{\"overview\":\"ok\",\"items\":[\"a\"]}"))));
        };

        AiProperties properties = new AiProperties();
        String baseSystem = "System instructions only.";
        String userData = "BEGIN DATA 1234\nhello\nEND DATA 1234";
        int overhead = AiChatGateway.structuredFormatOverheadChars(SampleSchema.class);
        int exactTotal = baseSystem.length() + overhead + userData.length();

        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable(Mockito.any())).thenReturn(new SimpleMeterRegistry());

        properties.getChat().setMaxPromptChars(exactTotal);
        AiChatGateway gateway = new AiChatGateway(
                ChatClient.builder(stubModel).build(),
                new AiResilience(Retry.ofDefaults("test"), CircuitBreaker.ofDefaults("test")),
                new AiMetrics(provider),
                properties,
                new AiProviderInfo("stub", "stub-model", null));

        AiStructuredCompletion<SampleSchema> completion = gateway.completeEntityWithSystemSchema(
                AiFeature.TASK_SUMMARY,
                baseSystem,
                userData,
                SampleSchema.class,
                256,
                v -> v);

        assertThat(completion.entity().overview()).isEqualTo("ok");
        List<Message> messages = capturedPrompt.get().getInstructions();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(messages.get(0).getText()).startsWith(baseSystem).contains("JSON");
        assertThat(messages.get(1).getMessageType()).isEqualTo(MessageType.USER);
        assertThat(messages.get(1).getText()).isEqualTo(userData);
        assertThat(messages.get(0).getText().length() + messages.get(1).getText().length())
                .isEqualTo(exactTotal);

        // One char smaller must reject BEFORE calling the model.
        capturedPrompt.set(null);
        properties.getChat().setMaxPromptChars(exactTotal - 1);
        assertThatThrownBy(() -> gateway.completeEntityWithSystemSchema(
                AiFeature.TASK_SUMMARY,
                baseSystem,
                userData,
                SampleSchema.class,
                256,
                v -> v))
                .isInstanceOf(AiPromptRejectedException.class);
        assertThat(capturedPrompt.get()).isNull();
    }

    @Test
    void appliesPerFeatureModelAndTemperatureWithoutAttachingResponseFormat() {
        AtomicReference<Prompt> capturedPrompt = new AtomicReference<>();
        ChatModel stubModel = prompt -> {
            capturedPrompt.set(prompt);
            return new ChatResponse(List.of(new Generation(
                    new AssistantMessage("{\"overview\":\"ok\",\"items\":[]}"))));
        };

        AiProperties properties = new AiProperties();
        properties.getTaskSummary().setModel("gpt-summary-override");
        properties.getTaskSummary().setTemperature(0.0);
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable(Mockito.any())).thenReturn(new SimpleMeterRegistry());

        AiChatGateway gateway = new AiChatGateway(
                ChatClient.builder(stubModel).build(),
                new AiResilience(Retry.ofDefaults("test"), CircuitBreaker.ofDefaults("test")),
                new AiMetrics(provider),
                properties,
                new AiProviderInfo(AiProviderInfo.OPENAI, "gpt-default", null));

        AiStructuredCompletion<SampleSchema> completion = gateway.completeEntityWithSystemSchema(
                AiFeature.TASK_SUMMARY, "System.", "User.", SampleSchema.class, 256, v -> v);

        assertThat(completion.model()).isEqualTo("gpt-summary-override");
        assertThat(capturedPrompt.get().getOptions()).isInstanceOf(OpenAiChatOptions.class);
        OpenAiChatOptions opts = (OpenAiChatOptions) capturedPrompt.get().getOptions();
        assertThat(opts.getModel()).isEqualTo("gpt-summary-override");
        assertThat(opts.getTemperature()).isEqualTo(0.0);
        assertThat(opts.getResponseFormat()).isNull();
    }
}
