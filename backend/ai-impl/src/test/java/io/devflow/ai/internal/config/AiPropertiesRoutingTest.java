package io.devflow.ai.internal.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;

@DisplayName("AiProperties per-feature routing defaults, validation, and AiMetrics counters (T-081)")
class AiPropertiesRoutingTest {

    private static ValidatorFactory validatorFactory;
    private static Validator validator;

    @BeforeAll
    static void setUpValidator() {
        validatorFactory = Validation.buildDefaultValidatorFactory();
        validator = validatorFactory.getValidator();
    }

    @AfterAll
    static void tearDownValidator() {
        validatorFactory.close();
    }

    @Test
    void defaultPropertiesMatchT081SpecWithoutYamlOverrides() {
        AiProperties properties = new AiProperties();

        assertThat(properties.getChat().getTemperature()).isEqualTo(0.2);
        assertThat(properties.getChat().getMaxTokens()).isEqualTo(1024);
        assertThat(properties.getChat().isStructuredOutputEnabled()).isTrue();
        assertThat(properties.getChat().getModel()).isNull();

        assertThat(properties.getCiSummary().getTemperature()).isEqualTo(0.0);
        assertThat(properties.getQa().getTemperature()).isEqualTo(0.0);
        assertThat(properties.getQa().getMaxOutputTokens()).isEqualTo(1024);
        assertThat(properties.getQa().getAbstentionMode()).isEqualTo(AiProperties.Qa.AbstentionMode.STRICT);
        assertThat(properties.getQa().getNliMaxTokens()).isEqualTo(80);
        assertThat(properties.getBreakdown().getTemperature()).isEqualTo(0.1);
        assertThat(properties.getBreakdown().getRepairTemperature()).isEqualTo(0.0);
        assertThat(properties.getBreakdown().isFewShotEnabled()).isFalse();
        assertThat(properties.getBreakdown().isBacklogContextEnabled()).isFalse();
        assertThat(properties.getBreakdown().getBacklogContextMaxTasks()).isEqualTo(10);

        assertThat(properties.getSuggestedFix().getTemperature()).isNull();
        assertThat(properties.getAiChecklist().getTemperature()).isNull();
        assertThat(properties.getTaskSummary().getTemperature()).isNull();
        assertThat(properties.getBoardDraft().getTemperature()).isNull();

        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    void resolvesDefaultTemperaturesAndInheritsChatTemperatureForUnsetFeatures() {
        AiProperties properties = new AiProperties();

        assertThat(properties.resolveFeatureOptions(AiFeature.CI_SUMMARY, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.0);
        assertThat(properties.resolveFeatureOptions(AiFeature.PROJECT_QA, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.0);
        assertThat(properties.resolveFeatureOptions(AiFeature.TASK_BREAKDOWN, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.1);

        for (AiFeature feature : new AiFeature[] {
                AiFeature.CHAT, AiFeature.SUGGESTED_FIX, AiFeature.AI_CHECKLIST,
                AiFeature.TASK_SUMMARY, AiFeature.BOARD_DRAFT }) {
            assertThat(properties.resolveFeatureOptions(feature, "gpt-4o-mini", null, null).temperature())
                    .as("default temperature for %s", feature)
                    .isEqualTo(0.2);
        }

        properties.getChat().setTemperature(0.4);
        assertThat(properties.resolveFeatureOptions(AiFeature.SUGGESTED_FIX, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.4);
        assertThat(properties.resolveFeatureOptions(AiFeature.CHAT, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.4);
        assertThat(properties.resolveFeatureOptions(AiFeature.CI_SUMMARY, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.0);
        assertThat(properties.resolveFeatureOptions(AiFeature.PROJECT_QA, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.0);
        assertThat(properties.resolveFeatureOptions(AiFeature.TASK_BREAKDOWN, "gpt-4o-mini", null, null).temperature())
                .isEqualTo(0.1);
    }

    @Test
    void callerTemperatureAndMaxTokensPrecedence() {
        AiProperties properties = new AiProperties();
        properties.getChat().setMaxTokens(256);
        properties.getBreakdown().setTemperature(0.7);
        properties.getCiSummary().setMaxOutputTokens(512);

        // null callerMaxTokens preserves chat.max-tokens (not feature.maxOutputTokens).
        AiProperties.ResolvedFeatureOptions ciDefault = properties.resolveFeatureOptions(
                AiFeature.CI_SUMMARY, "gpt-4o-mini", null, null);
        assertThat(ciDefault.maxTokens()).isEqualTo(256);
        assertThat(ciDefault.temperature()).isEqualTo(0.0);

        // Explicit callerMaxTokens and callerTemperature (including 0.0) override feature and chat defaults.
        AiProperties.ResolvedFeatureOptions breakdownRepair = properties.resolveFeatureOptions(
                AiFeature.TASK_BREAKDOWN, "gpt-4o-mini", 2048, 0.0);
        assertThat(breakdownRepair.maxTokens()).isEqualTo(2048);
        assertThat(breakdownRepair.temperature()).isEqualTo(0.0);

        AiProperties.ResolvedFeatureOptions breakdownCustom = properties.resolveFeatureOptions(
                AiFeature.TASK_BREAKDOWN, "gpt-4o-mini", 1500, 1.25);
        assertThat(breakdownCustom.maxTokens()).isEqualTo(1500);
        assertThat(breakdownCustom.temperature()).isEqualTo(1.25);
    }

    @ParameterizedTest
    @EnumSource(AiFeature.class)
    void perFeatureModelOverrideAndBlankOrNullFallback(AiFeature feature) {
        AiProperties properties = new AiProperties();
        String providerDefault = "  gemini-3.5-flash-lite  ";

        setFeatureModel(properties, feature, null);
        assertThat(properties.resolveFeatureOptions(feature, providerDefault, null, null).model())
                .isEqualTo("gemini-3.5-flash-lite");

        setFeatureModel(properties, feature, "");
        assertThat(properties.resolveFeatureOptions(feature, providerDefault, null, null).model())
                .isEqualTo("gemini-3.5-flash-lite");

        setFeatureModel(properties, feature, "   \t  ");
        assertThat(properties.resolveFeatureOptions(feature, providerDefault, null, null).model())
                .isEqualTo("gemini-3.5-flash-lite");

        setFeatureModel(properties, feature, "  gpt-4o-" + feature.tag() + " ");
        assertThat(properties.resolveFeatureOptions(feature, providerDefault, null, null).model())
                .isEqualTo("gpt-4o-" + feature.tag());

        setFeatureModel(properties, feature, null);
        assertThat(properties.resolveFeatureOptions(feature, null, null, null).model()).isNull();
    }

    @Test
    void resolveFeatureOptionsRejectsNullFeature() {
        AiProperties properties = new AiProperties();
        assertThatThrownBy(() -> properties.resolveFeatureOptions(null, "gpt-4o-mini", null, null))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(doubles = { -0.1, -0.001, 2.001, 2.5 })
    void rejectsTemperaturesOutsideZeroToTwo(double invalid) {
        AiProperties properties = new AiProperties();
        properties.getBreakdown().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("breakdown.temperature");

        properties = new AiProperties();
        properties.getBreakdown().setRepairTemperature(invalid);
        assertThat(violationPaths(properties)).contains("breakdown.repairTemperature");

        properties = new AiProperties();
        properties.getCiSummary().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("ciSummary.temperature");

        properties = new AiProperties();
        properties.getQa().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("qa.temperature");

        properties = new AiProperties();
        properties.getSuggestedFix().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("suggestedFix.temperature");

        properties = new AiProperties();
        properties.getAiChecklist().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("aiChecklist.temperature");

        properties = new AiProperties();
        properties.getTaskSummary().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("taskSummary.temperature");

        properties = new AiProperties();
        properties.getBoardDraft().setTemperature(invalid);
        assertThat(violationPaths(properties)).contains("boardDraft.temperature");
    }

    @ParameterizedTest
    @ValueSource(doubles = { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY })
    void rejectsNonFiniteTemperatures(double nonFinite) {
        AiProperties breakdown = new AiProperties();
        breakdown.getBreakdown().setTemperature(nonFinite);
        assertThat(violationPaths(breakdown)).contains("breakdown.temperature");

        AiProperties repair = new AiProperties();
        repair.getBreakdown().setRepairTemperature(nonFinite);
        assertThat(violationPaths(repair)).contains("breakdown.repairTemperature");

        AiProperties chat = new AiProperties();
        chat.getChat().setTemperature(nonFinite);
        assertThat(violationPaths(chat)).contains("chat.temperature");
    }

    @ParameterizedTest
    @ValueSource(doubles = { 0.0, 0.1, 1.0, 2.0 })
    void acceptsBoundaryTemperatures(double valid) {
        AiProperties properties = new AiProperties();
        properties.getBreakdown().setTemperature(valid);
        properties.getBreakdown().setRepairTemperature(valid);
        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    void rejectsInvalidModelOverridesAndAcceptsValidOnes() {
        AiProperties valid = new AiProperties();
        valid.getBreakdown().setModel("a".repeat(AiProperties.MAX_MODEL_LENGTH));
        valid.getCiSummary().setModel("");
        valid.getQa().setModel("models/gemini-2.5-flash:latest");
        assertThat(validator.validate(valid)).isEmpty();

        AiProperties tooLong = new AiProperties();
        tooLong.getBreakdown().setModel("a".repeat(AiProperties.MAX_MODEL_LENGTH + 1));
        assertThat(violationPaths(tooLong)).contains("breakdown.model");

        AiProperties withSpace = new AiProperties();
        withSpace.getQa().setModel("gpt 4o");
        assertThat(violationPaths(withSpace)).contains("qa.model");

        AiProperties withNewline = new AiProperties();
        withNewline.getCiSummary().setModel("gpt-4o\n");
        assertThat(violationPaths(withNewline)).contains("ciSummary.model");

        AiProperties withControl = new AiProperties();
        withControl.getChat().setModel("gpt-4o\u0000");
        assertThat(violationPaths(withControl)).contains("chat.model");

        AiProperties withTab = new AiProperties();
        withTab.getSuggestedFix().setModel("gpt-4o\tmini");
        assertThat(violationPaths(withTab)).contains("suggestedFix.model");
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 0, 51, 100 })
    void rejectsBacklogContextMaxTasksOutsideRange(int invalid) {
        AiProperties properties = new AiProperties();
        properties.getBreakdown().setBacklogContextMaxTasks(invalid);
        assertThat(violationPaths(properties)).contains("breakdown.backlogContextMaxTasks");
    }

    @ParameterizedTest
    @ValueSource(ints = { 1, 10, 50 })
    void acceptsBacklogContextMaxTasksWithinRange(int valid) {
        AiProperties properties = new AiProperties();
        properties.getBreakdown().setBacklogContextMaxTasks(valid);
        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    void recordsT081AiMetricsCountersAndSuppressesZeroOrNegativeWastedTokens() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable(Mockito.any())).thenReturn(registry);
        AiMetrics metrics = new AiMetrics(provider);

        metrics.recordBreakdownRepairRetry("validation_failed");
        metrics.recordBreakdownRepairRetry("invalid_json");
        metrics.recordBreakdownRepairRetry("unexpected_free_text");
        metrics.recordBreakdownRepairRetry(null);

        assertThat(registry.counter("devflow.ai.breakdown.repair_retries", "reason", "validation_failed").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.breakdown.repair_retries", "reason", "invalid_json").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.breakdown.repair_retries", "reason", "other").count())
                .isEqualTo(2.0);

        metrics.recordBreakdownWastedTokens(0, -5);
        assertThat(registry.find("devflow.ai.breakdown.wasted_tokens").counters()).isEmpty();

        metrics.recordBreakdownWastedTokens(120, 45);
        assertThat(registry.counter("devflow.ai.breakdown.wasted_tokens", "type", "prompt").count()).isEqualTo(120.0);
        assertThat(registry.counter("devflow.ai.breakdown.wasted_tokens", "type", "completion").count())
                .isEqualTo(45.0);

        metrics.recordStructuredOutputFallback(AiFeature.TASK_BREAKDOWN);
        metrics.recordStructuredOutputFallback(AiFeature.SUGGESTED_FIX);
        assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "breakdown").count())
                .isEqualTo(1.0);
        assertThat(registry.counter("devflow.ai.structured_output.fallbacks", "feature", "suggested_fix").count())
                .isEqualTo(1.0);
    }

    @Test
    void validatesQaAbstentionModeAndNliMaxTokensBounds() {
        AiProperties nullMode = new AiProperties();
        nullMode.getQa().setAbstentionMode(null);
        assertThat(violationPaths(nullMode)).contains("qa.abstentionMode");

        AiProperties balanced = new AiProperties();
        balanced.getQa().setAbstentionMode(AiProperties.Qa.AbstentionMode.BALANCED);
        assertThat(validator.validate(balanced)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = { -1, 0, 31, 513, 1024 })
    void rejectsQaNliMaxTokensOutsideRange(int invalid) {
        AiProperties properties = new AiProperties();
        properties.getQa().setNliMaxTokens(invalid);
        assertThat(violationPaths(properties)).contains("qa.nliMaxTokens");
    }

    @ParameterizedTest
    @ValueSource(ints = { 32, 80, 512 })
    void acceptsQaNliMaxTokensWithinRange(int valid) {
        AiProperties properties = new AiProperties();
        properties.getQa().setNliMaxTokens(valid);
        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    void recordsT082QaAbstentionAndNliCheckMetricsWithLowCardinalityClamping() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        ObjectProvider<MeterRegistry> provider = Mockito.mock(ObjectProvider.class);
        Mockito.when(provider.getIfAvailable(Mockito.any())).thenReturn(registry);
        AiMetrics metrics = new AiMetrics(provider);

        for (String reason : new String[] {
                "unanswerable", "missing_element", "loose_abstention", "nli_rejected", "exhausted" }) {
            metrics.recordQaAbstention(reason);
            assertThat(registry.counter("devflow.ai.qa.abstentions", "reason", reason).count()).isEqualTo(1.0);
        }
        metrics.recordQaAbstention("unexpected_reason");
        metrics.recordQaAbstention("");
        metrics.recordQaAbstention(null);
        assertThat(registry.counter("devflow.ai.qa.abstentions", "reason", "other").count()).isEqualTo(3.0);
        assertThat(registry.find("devflow.ai.qa.abstentions").tag("reason", "unexpected_reason").counter()).isNull();

        for (String outcome : new String[] { "supported", "rejected", "fail_open" }) {
            metrics.recordQaNliCheck(outcome);
            assertThat(registry.counter("devflow.ai.qa.nli_checks", "outcome", outcome).count()).isEqualTo(1.0);
        }
        metrics.recordQaNliCheck("unexpected_outcome");
        metrics.recordQaNliCheck("");
        metrics.recordQaNliCheck(null);
        assertThat(registry.counter("devflow.ai.qa.nli_checks", "outcome", "other").count()).isEqualTo(3.0);
        assertThat(registry.find("devflow.ai.qa.nli_checks").tag("outcome", "unexpected_outcome").counter()).isNull();
    }

    private static Set<String> violationPaths(AiProperties properties) {
        return validator.validate(properties).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(java.util.stream.Collectors.toSet());
    }

    private static void setFeatureModel(AiProperties properties, AiFeature feature, String model) {
        switch (feature) {
            case CHAT -> properties.getChat().setModel(model);
            case TASK_BREAKDOWN -> properties.getBreakdown().setModel(model);
            case CI_SUMMARY -> properties.getCiSummary().setModel(model);
            case PROJECT_QA, PROJECT_FILTER, PROJECT_EXPLANATION -> properties.getQa().setModel(model);
            case SUGGESTED_FIX -> properties.getSuggestedFix().setModel(model);
            case AI_CHECKLIST -> properties.getAiChecklist().setModel(model);
            case TASK_SUMMARY -> properties.getTaskSummary().setModel(model);
            case BOARD_DRAFT -> properties.getBoardDraft().setModel(model);
        }
    }
}
