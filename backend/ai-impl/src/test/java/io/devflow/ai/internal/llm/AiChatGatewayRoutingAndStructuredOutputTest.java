package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.ProviderResponseErrorHandler.NonTransientProviderException;
import io.devflow.ai.internal.llm.ProviderResponseErrorHandler.TransientProviderException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("AiChatGateway per-feature routing, native JSON schema, fallback, and failureObserver")
class AiChatGatewayRoutingAndStructuredOutputTest {

    record SampleItem(String title, List<String> tags) {}

    @Test
    void openAiAndGeminiReceiveOpenAiChatOptionsWithNativeResponseFormatAndNoPromptDump() {
        for (String provider : new String[] { AiProviderInfo.OPENAI, AiProviderInfo.GEMINI }) {
            List<Prompt> captured = new ArrayList<>();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            AiProperties properties = new AiProperties();
            properties.getBreakdown().setModel("custom-breakdown-model");
            properties.getBreakdown().setTemperature(0.1);

            AiChatGateway gateway = gatewayFor(provider, "default-model", properties, registry, prompt -> {
                captured.add(prompt);
                return responseWith("{\"title\":\"Ship\",\"tags\":[\"api\"]}", "custom-breakdown-model", 20, 10);
            });

            AiStructuredCompletion<SampleItem> result = gateway.completeEntity(
                    AiFeature.TASK_BREAKDOWN, "System", "User request", SampleItem.class, 1500, v -> v);

            assertThat(result.entity()).isEqualTo(new SampleItem("Ship", List.of("api")));
            assertThat(captured).hasSize(1);
            Prompt sent = captured.get(0);
            assertThat(sent.getOptions()).isInstanceOf(OpenAiChatOptions.class);
            OpenAiChatOptions opts = (OpenAiChatOptions) sent.getOptions();
            assertThat(opts.getModel()).isEqualTo("custom-breakdown-model");
            assertThat(opts.getTemperature()).isEqualTo(0.1);
            assertThat(opts.getMaxTokens()).isEqualTo(1500);
            assertThat(opts.getResponseFormat()).isNotNull();
            assertThat(opts.getResponseFormat().getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
            assertThat(opts.getResponseFormat().getJsonSchema().getName()).isEqualTo("sample_item");
            assertThat(opts.getResponseFormat().getJsonSchema().getStrict()).isTrue();
            assertThat(sent.getUserMessage().getText()).isEqualTo("User request").doesNotContain("JSON Schema");
        }
    }

    @Test
    void deterministicStubAndDisabledFlagUseStandardChatOptionsOrLegacyTextFormat() {
        for (String provider : new String[] { AiProviderInfo.DETERMINISTIC, "stub" }) {
            AtomicReference<Prompt> captured = new AtomicReference<>();
            AiChatGateway gateway = gatewayFor(provider, "model-x", new AiProperties(), new SimpleMeterRegistry(),
                    prompt -> {
                        captured.set(prompt);
                        return responseWith("{\"title\":\"Ok\",\"tags\":[]}", "model-x", 5, 5);
                    });

            AiStructuredCompletion<SampleItem> result = gateway.completeEntity(
                    AiFeature.TASK_BREAKDOWN, "System", "User request", SampleItem.class, 500, v -> v);

            assertThat(result.entity().title()).isEqualTo("Ok");
            ChatOptions opts = captured.get().getOptions();
            assertThat(opts).isNotInstanceOf(OpenAiChatOptions.class);
            assertThat(opts.getModel()).isEqualTo("model-x");
            assertThat(opts.getTemperature()).isEqualTo(0.1);
            assertThat(opts.getMaxTokens()).isEqualTo(500);
            assertThat(captured.get().getUserMessage().getText()).startsWith("User request\n\n").contains("JSON");
        }

        // OpenAI with structuredOutputEnabled=false sends OpenAiChatOptions without responseFormat.
        AiProperties disabled = new AiProperties();
        disabled.getChat().setStructuredOutputEnabled(false);
        AtomicReference<Prompt> captured = new AtomicReference<>();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", disabled, new SimpleMeterRegistry(),
                prompt -> {
                    captured.set(prompt);
                    return responseWith("{\"title\":\"Legacy\",\"tags\":[]}", "gpt-4o-mini", 5, 5);
                });

        gateway.completeEntity(AiFeature.TASK_BREAKDOWN, "System", "User request", SampleItem.class, 500, v -> v);

        OpenAiChatOptions opts = (OpenAiChatOptions) captured.get().getOptions();
        assertThat(opts.getResponseFormat()).isNull();
        assertThat(captured.get().getUserMessage().getText()).startsWith("User request\n\n").contains("JSON");
    }

    @Test
    void nonObjectSchemaFallsBackSafelyToLegacyTextFormatWithoutIncrementingFallbackCounter() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicReference<Prompt> captured = new AtomicReference<>();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(), registry,
                prompt -> {
                    captured.set(prompt);
                    return responseWith("\"hello\"", "gpt-4o-mini", 5, 2);
                });

        gateway.completeEntity(AiFeature.CHAT, "System", "User", String.class, 100, v -> v);

        OpenAiChatOptions opts = (OpenAiChatOptions) captured.get().getOptions();
        assertThat(opts.getResponseFormat()).isNull();
        assertThat(registry.find("devflow.ai.structured_output.fallbacks").counters()).isEmpty();
    }

    @Test
    void fallsBackOnceOnUnsupportedResponseFormatAndRecordsSingleSuccessOutcome() {
        for (int status : new int[] { 400, 422 }) {
            List<Prompt> captured = new ArrayList<>();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            AiResilience resilience = resilience();
            AiChatGateway gateway = new AiChatGateway(
                    ChatClient.builder(prompt -> {
                        captured.add(prompt);
                        if (captured.size() == 1) {
                            NonTransientProviderException error = new NonTransientProviderException(
                                    status, ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);
                            throw status == 422 ? new RuntimeException("wrapped", error) : error;
                        }
                        return responseWith("{\"title\":\"Fallback\",\"tags\":[\"ok\"]}", "", 12, 8);
                    }).build(),
                    resilience,
                    metrics(registry),
                    new AiProperties(),
                    new AiProviderInfo(AiProviderInfo.OPENAI, "gpt-default", null));

            AiStructuredCompletion<SampleItem> result = gateway.completeEntity(
                    AiFeature.SUGGESTED_FIX, "System", "User {\"raw\":1}", SampleItem.class, 500, v -> v);

            assertThat(result.entity().title()).isEqualTo("Fallback");
            assertThat(result.model()).isEqualTo("gpt-default");
            assertThat(captured).hasSize(2);
            assertThat(((OpenAiChatOptions) captured.get(0).getOptions()).getResponseFormat()).isNotNull();
            assertThat(((OpenAiChatOptions) captured.get(1).getOptions()).getResponseFormat()).isNull();
            assertThat(captured.get(1).getUserMessage().getText()).startsWith("User {\"raw\":1}\n\n").contains("JSON");
            assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "suggested_fix").count())
                    .isEqualTo(1.0);
            assertThat(registry.counter("devflow.ai.requests", "feature", "suggested_fix", "result", "success").count())
                    .isEqualTo(1.0);
            assertThat(registry.counter("devflow.ai.requests", "feature", "suggested_fix", "result", "error").count())
                    .isZero();
            assertThat(resilience.circuitBreaker().getMetrics().getNumberOfFailedCalls()).isZero();
        }
    }

    @Test
    void fallbackFailureDoesNotLoop() {
        AtomicInteger calls = new AtomicInteger();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-default", new AiProperties(), registry,
                prompt -> {
                    calls.incrementAndGet();
                    throw new NonTransientProviderException(400,
                            ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);
                });

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, v -> v))
                .isInstanceOf(AiProviderUnavailableException.class);

        assertThat(calls.get()).isEqualTo(2);
        assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "error").count())
                .isEqualTo(1.0);
    }

    @Test
    void fallbackRejectsWithPromptTooLargeWhenLegacyFormatExceedsMaxPromptChars() {
        AiProperties properties = new AiProperties();
        String system = "System";
        String user = "User prompt";
        int overhead = AiChatGateway.structuredFormatOverheadChars(SampleItem.class);
        properties.getChat().setMaxPromptChars(system.length() + user.length() + overhead - 1);

        AtomicInteger calls = new AtomicInteger();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicReference<AiChatGateway.StructuredAttemptFailure> observed = new AtomicReference<>();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-default", properties, registry, prompt -> {
            calls.incrementAndGet();
            throw new NonTransientProviderException(400, ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);
        });

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, system, user, SampleItem.class, 500, null, v -> v, observed::set))
                .isInstanceOf(AiPromptRejectedException.class)
                .extracting("code").isEqualTo(AiChatGateway.PROMPT_TOO_LARGE);

        assertThat(calls.get()).isEqualTo(1);
        assertThat(observed.get()).isNull();
        assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count()).isZero();
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "rejected").count())
                .isEqualTo(1.0);
    }

    @Test
    void neverFallsBackOnUnrelated400OrOtherStatuses() {
        List<RuntimeException> failures = List.of(
                new NonTransientProviderException(400, null),
                new NonTransientProviderException(401, null),
                new NonTransientProviderException(403, null),
                new NonTransientProviderException(404, null),
                new NonTransientProviderException(429, ProviderResponseErrorHandler.INSUFFICIENT_QUOTA),
                new TransientProviderException(500));

        for (RuntimeException failure : failures) {
            AtomicInteger calls = new AtomicInteger();
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            AiProperties properties = new AiProperties();
            AiResilience singleAttempt = resilience(1);
            AiChatGateway gateway = new AiChatGateway(
                    ChatClient.builder(prompt -> {
                        calls.incrementAndGet();
                        throw failure;
                    }).build(),
                    singleAttempt,
                    metrics(registry),
                    properties,
                    new AiProviderInfo(AiProviderInfo.OPENAI, "gpt-default", null));

            AtomicReference<AiChatGateway.StructuredAttemptFailure> observed = new AtomicReference<>();
            assertThatThrownBy(() -> gateway.completeEntity(
                    AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null, v -> v, observed::set))
                    .isInstanceOf(AiProviderUnavailableException.class);

            assertThat(calls.get()).as("calls for %s", failure.getMessage()).isEqualTo(1);
            assertThat(observed.get()).isNull();
            assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count())
                    .isZero();
        }
    }

    @Test
    void resolvedModelUsedWhenProviderOmitsModelInMetadata() {
        AiProperties properties = new AiProperties();
        properties.getQa().setModel("gpt-4o-qa");
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", properties, new SimpleMeterRegistry(),
                prompt -> responseWith("{\"title\":\"Ok\",\"tags\":[]}", null, 11, 4));

        AiStructuredCompletion<SampleItem> completion = gateway.completeEntity(
                AiFeature.PROJECT_QA, "System", "Question", SampleItem.class, 300, v -> v);

        assertThat(completion.model()).isEqualTo("gpt-4o-qa");
    }

    @Test
    void temperatureOverrideTakesPrecedenceIncludingZero() {
        AtomicReference<Prompt> captured = new AtomicReference<>();
        AiProperties properties = new AiProperties();
        properties.getBreakdown().setTemperature(0.6);
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", properties, new SimpleMeterRegistry(),
                prompt -> {
                    captured.set(prompt);
                    return responseWith("{\"title\":\"Ok\",\"tags\":[]}", "gpt-4o-mini", 10, 5);
                });

        gateway.completeEntity(AiFeature.TASK_BREAKDOWN, "System", "Repair", SampleItem.class, 1000, 0.0, v -> v, null);

        assertThat(((OpenAiChatOptions) captured.get().getOptions()).getTemperature()).isEqualTo(0.0);
    }

    @Test
    void failureObserverFiresOnBlankAndMalformedJsonWithoutLeakingRawText() {
        String canary = "SECRET-MODEL-CANARY-9912";
        AtomicReference<AiChatGateway.StructuredAttemptFailure> observed = new AtomicReference<>();
        AiChatGateway blankGateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(),
                new SimpleMeterRegistry(), prompt -> responseWith("   ", "gpt-4o-mini", 33, 2));

        assertThatThrownBy(() -> blankGateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null, v -> v, observed::set))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThat(observed.get()).isEqualTo(new AiChatGateway.StructuredAttemptFailure("   ", true, 33, 2));

        observed.set(null);
        String broken = "```json\n{\"title\":\"" + canary;
        AiChatGateway badJsonGateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(),
                new SimpleMeterRegistry(), prompt -> responseWith(broken, "gpt-4o-mini", 44, 19));

        assertThatThrownBy(() -> badJsonGateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null, v -> v, observed::set))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessageNotContaining(canary);
        assertThat(observed.get()).isEqualTo(new AiChatGateway.StructuredAttemptFailure(broken, true, 44, 19));
    }

    @Test
    void failureObserverFiresWithParseFailedFalseOnValidatorThrowOrNullReturn() {
        String raw = "{\"title\":\"Bad\",\"tags\":[]}";
        AtomicReference<AiChatGateway.StructuredAttemptFailure> observed = new AtomicReference<>();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(),
                new SimpleMeterRegistry(), prompt -> responseWith(raw, "gpt-4o-mini", 50, 25));

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null,
                item -> {
                    throw new AiMalformedOutputException("tags empty");
                },
                observed::set))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage("tags empty");
        assertThat(observed.get()).isEqualTo(new AiChatGateway.StructuredAttemptFailure(raw, false, 50, 25));

        observed.set(null);
        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null,
                item -> null,
                observed::set))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThat(observed.get()).isEqualTo(new AiChatGateway.StructuredAttemptFailure(raw, false, 50, 25));
    }

    @Test
    void failureObserverNeverFiresOnPromptRejection() {
        AtomicReference<AiChatGateway.StructuredAttemptFailure> observed = new AtomicReference<>();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(),
                new SimpleMeterRegistry(), prompt -> {
                    throw new AssertionError("model must not be called");
                });

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "   ", SampleItem.class, 500, null, v -> v, observed::set))
                .isInstanceOf(AiPromptRejectedException.class)
                .extracting("code").isEqualTo(AiChatGateway.PROMPT_EMPTY);
        assertThat(observed.get()).isNull();

        AiChatGateway nonNative = gatewayFor(AiProviderInfo.DETERMINISTIC, "det", new AiProperties(),
                new SimpleMeterRegistry(), prompt -> {
                    throw new AssertionError("model must not be called");
                });
        assertThatThrownBy(() -> nonNative.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "   ", SampleItem.class, 500, null, v -> v, observed::set))
                .isInstanceOf(AiPromptRejectedException.class)
                .extracting("code").isEqualTo(AiChatGateway.PROMPT_EMPTY);
        assertThat(observed.get()).isNull();
    }

    @Test
    void structuredAttemptFailureTruncatesSurrogateSafeAndClampsTokens() {
        AiChatGateway.StructuredAttemptFailure fromNull =
                new AiChatGateway.StructuredAttemptFailure(null, true, -10, -1);
        assertThat(fromNull.rawText()).isEmpty();
        assertThat(fromNull.promptTokens()).isZero();
        assertThat(fromNull.completionTokens()).isZero();

        String emoji = "\uD83D\uDE80";
        String withBoundarySurrogate = "a".repeat(AiChatGateway.StructuredAttemptFailure.MAX_RAW_TEXT_CHARS - 1)
                + emoji + "z";
        AiChatGateway.StructuredAttemptFailure truncated =
                new AiChatGateway.StructuredAttemptFailure(withBoundarySurrogate, true, 12, 34);
        assertThat(truncated.rawText()).hasSize(AiChatGateway.StructuredAttemptFailure.MAX_RAW_TEXT_CHARS - 1);
        assertThat(Character.isHighSurrogate(truncated.rawText().charAt(truncated.rawText().length() - 1))).isFalse();
        assertThat(truncated.promptTokens()).isEqualTo(12);
        assertThat(truncated.completionTokens()).isEqualTo(34);
    }

    @Test
    void usesNativeStructuredOutputReflectsProviderFlagAndSchemaAvailability() {
        ChatModel noop = prompt -> {
            throw new AssertionError("model must not be called");
        };
        AiProperties enabled = new AiProperties();
        AiProperties disabled = new AiProperties();
        disabled.getChat().setStructuredOutputEnabled(false);

        AiChatGateway openAi = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", enabled, new SimpleMeterRegistry(),
                noop);
        AiChatGateway gemini = gatewayFor(AiProviderInfo.GEMINI, "gemini-2.5-flash", enabled,
                new SimpleMeterRegistry(), noop);
        AiChatGateway deterministic = gatewayFor(AiProviderInfo.DETERMINISTIC, "det", enabled,
                new SimpleMeterRegistry(), noop);
        AiChatGateway stub = gatewayFor("stub", "stub-model", enabled, new SimpleMeterRegistry(), noop);
        AiChatGateway openAiDisabled = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", disabled,
                new SimpleMeterRegistry(), noop);

        assertThat(openAi.usesNativeStructuredOutput(SampleItem.class)).isTrue();
        assertThat(gemini.usesNativeStructuredOutput(SampleItem.class)).isTrue();
        assertThat(deterministic.usesNativeStructuredOutput(SampleItem.class)).isFalse();
        assertThat(stub.usesNativeStructuredOutput(SampleItem.class)).isFalse();
        assertThat(openAiDisabled.usesNativeStructuredOutput(SampleItem.class)).isFalse();
        assertThat(openAi.usesNativeStructuredOutput(String.class)).isFalse();
        assertThat(openAi.usesNativeStructuredOutput(null)).isFalse();
    }

    @Test
    void throwingFailureObserverPreservesMalformedOutputAndInvalidOutputMetric() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(), registry,
                prompt -> responseWith("{not-json", "gpt-4o-mini", 15, 5));

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null, v -> v,
                failure -> {
                    throw new IllegalStateException("observer exploded");
                }))
                .isInstanceOf(AiMalformedOutputException.class);
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "invalid_output").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "error").count())
                .isZero();

        AiChatGateway validJsonGateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(), registry,
                prompt -> responseWith("{\"title\":\"Ok\",\"tags\":[]}", "gpt-4o-mini", 15, 5));
        assertThatThrownBy(() -> validJsonGateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null,
                item -> {
                    throw new AiMalformedOutputException("tags required");
                },
                failure -> {
                    throw new IllegalStateException("observer exploded on validation");
                }))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage("tags required");
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "invalid_output").count())
                .isEqualTo(2.0);
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "error").count())
                .isZero();
    }

    @Test
    void fallbackSucceedsThenFailsValidationFiresFailureObserverWithParseFailedFalse() {
        AtomicInteger calls = new AtomicInteger();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AtomicReference<AiChatGateway.StructuredAttemptFailure> observed = new AtomicReference<>();
        String fallbackJson = "{\"title\":\"Invalid\",\"tags\":[]}";
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(), registry,
                prompt -> {
                    if (calls.incrementAndGet() == 1) {
                        throw new NonTransientProviderException(400,
                                ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);
                    }
                    return responseWith(fallbackJson, "gpt-4o-mini", 77, 23);
                });

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, null,
                item -> {
                    throw new AiMalformedOutputException("tags empty");
                },
                observed::set))
                .isInstanceOf(AiMalformedOutputException.class)
                .hasMessage("tags empty");

        assertThat(calls.get()).isEqualTo(2);
        assertThat(observed.get()).isEqualTo(new AiChatGateway.StructuredAttemptFailure(fallbackJson, false, 77, 23));
        assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "invalid_output").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.requests", "feature", "breakdown", "result", "error").count())
                .isZero();
    }

    @Test
    void nonQuotaHttp429NeverFallsBackToTextFormat() {
        List<Prompt> captured = new ArrayList<>();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiChatGateway gateway = gatewayFor(AiProviderInfo.OPENAI, "gpt-4o-mini", new AiProperties(), registry,
                prompt -> {
                    captured.add(prompt);
                    throw new TransientProviderException(429);
                });

        assertThatThrownBy(() -> gateway.completeEntity(
                AiFeature.TASK_BREAKDOWN, "System", "User", SampleItem.class, 500, v -> v))
                .isInstanceOf(AiProviderUnavailableException.class);

        assertThat(captured).hasSize(2);
        assertThat(captured).allSatisfy(p -> assertThat(((OpenAiChatOptions) p.getOptions()).getResponseFormat())
                .isNotNull());
        assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count()).isZero();
    }

    @Test
    void httpStatusAndReasonWalkCauseChainWithCycleGuard() {
        NonTransientProviderException inner = new NonTransientProviderException(
                422, ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);
        RuntimeException wrapped = new RuntimeException("outer", new IllegalStateException("mid", inner));
        assertThat(AiChatGateway.httpStatus(wrapped)).isEqualTo(422);
        assertThat(AiChatGateway.reason(wrapped)).isEqualTo(ProviderResponseErrorHandler.UNSUPPORTED_RESPONSE_FORMAT);

        RuntimeException wrappedTransient = new RuntimeException("outer", new TransientProviderException(503));
        assertThat(AiChatGateway.httpStatus(wrappedTransient)).isEqualTo(503);
        assertThat(AiChatGateway.reason(wrappedTransient)).isEqualTo("n/a");

        RuntimeException wrappedNullReason = new RuntimeException("outer", new NonTransientProviderException(400, null));
        assertThat(AiChatGateway.httpStatus(wrappedNullReason)).isEqualTo(400);
        assertThat(AiChatGateway.reason(wrappedNullReason)).isEqualTo("n/a");

        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertThat(AiChatGateway.httpStatus(a)).isEqualTo("n/a");
        assertThat(AiChatGateway.reason(a)).isEqualTo("n/a");
        assertThat(AiChatGateway.httpStatus(null)).isEqualTo("n/a");
        assertThat(AiChatGateway.reason(null)).isEqualTo("n/a");
    }

    private static AiChatGateway gatewayFor(String provider, String model, AiProperties properties,
            SimpleMeterRegistry registry, ChatModel chatModel) {
        return new AiChatGateway(
                ChatClient.builder(chatModel).build(),
                resilience(),
                metrics(registry),
                properties,
                new AiProviderInfo(provider, model, null));
    }

    private static AiResilience resilience() {
        return resilience(2);
    }

    private static AiResilience resilience(int maxAttempts) {
        Retry retry = Retry.of("test", RetryConfig.custom()
                .maxAttempts(maxAttempts)
                .waitDuration(Duration.ofMillis(1))
                .retryOnException(AiChatGateway::isTransient)
                .build());
        CircuitBreaker breaker = CircuitBreaker.of("test", CircuitBreakerConfig.custom()
                .ignoreException(AiChatGateway::isNonTransientAiFailure)
                .build());
        return new AiResilience(retry, breaker);
    }

    private static AiMetrics metrics(SimpleMeterRegistry registry) {
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable(Mockito.any())).thenReturn(registry);
        return new AiMetrics(provider);
    }

    private static ChatResponse responseWith(String content, String model, int promptTokens, int completionTokens) {
        ChatResponseMetadata.Builder meta = ChatResponseMetadata.builder()
                .usage(new DefaultUsage(promptTokens, completionTokens));
        if (model != null) {
            meta.model(model);
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), meta.build());
    }
}
