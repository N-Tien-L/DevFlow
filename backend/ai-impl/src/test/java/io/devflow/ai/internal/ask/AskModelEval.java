package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.llm.AiChatClientConfig;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.llm.AiProviderInfo;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * Asks the configured model every labelled question and writes the accuracy per field. Paid calls: run it only with
 * {@code ./gradlew :ai-impl:askModelEval -PaskEval}.
 */
@Tag("ai-eval")
class AskModelEval {

    @Test
    void measuresTheModel() throws IOException {
        var properties = properties();
        var meters = new SimpleMeterRegistry();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(AiProperties.class, () -> properties);
            context.registerBean(SimpleMeterRegistry.class, () -> meters);
            context.register(AiChatClientConfig.class, AiMetrics.class, AiChatGateway.class);
            context.refresh();
            var model = new AskModel(context.getBean(AiChatGateway.class), properties);
            write(measure(model), meters);
        }
    }

    private static AiProperties properties() {
        var properties = new AiProperties();
        var provider = AiProperties.Provider.valueOf(
                Objects.requireNonNullElse(System.getenv("AI_PROVIDER"), "deterministic").toUpperCase(Locale.ROOT));
        assertThat(provider).as("AI_PROVIDER must be openai or gemini")
                .isNotEqualTo(AiProperties.Provider.DETERMINISTIC);
        properties.setProvider(provider);
        var endpoint = properties.endpoint(provider);
        String prefix = provider.name();
        endpoint.setApiKey(System.getenv(prefix + "_API_KEY"));
        String model = System.getenv(prefix + "_MODEL");
        if (model != null) endpoint.setModel(model);
        assertThat(AiProviderInfo.resolve(properties).isDeterministic())
                .as(prefix + "_API_KEY must be set").isFalse();
        return properties;
    }

    /** A field counts for a question when it is expected or given. */
    private static Map<String, Object> measure(AskModel model) {
        var facts = AskQuestions.project().facts();
        var right = new LinkedHashMap<String, Integer>();
        var seen = new LinkedHashMap<String, Integer>();
        int questions = 0;
        int exact = 0;
        for (var question : AskQuestions.all()) {
            // Rules alone answer these two, and the model is never asked them.
            if ("REVIEWERS".equals(String.valueOf(question.missing()))) continue;
            Interpretation read;
            try {
                read = model.read(question.q(), question.before(), facts);
            } catch (AiMalformedOutputException | AiPromptRejectedException unusable) {
                read = new Interpretation.Unknown("", Interpretation.Why.MALFORMED);
            }
            questions++;
            if (AskQuestions.matches(question, read)) exact++;
            count(right, seen, "kind", question.kind(), AskQuestions.kindOf(read));
            if (question.expected() != null) {
                Map<String, String> wanted = FilterFields.of(question.expected());
                Map<String, String> got = read instanceof Interpretation.Filtered found
                        ? FilterFields.of(found.filter()) : Map.of();
                var fields = new java.util.LinkedHashSet<>(wanted.keySet());
                fields.addAll(got.keySet());
                fields.forEach(field -> count(right, seen, field, wanted.get(field), got.get(field)));
            }
        }
        var accuracy = new LinkedHashMap<String, Object>();
        seen.forEach((field, total) -> accuracy.put(field,
                Map.of("right", right.getOrDefault(field, 0), "total", total)));
        return new LinkedHashMap<>(Map.of("questions", questions, "exact", exact, "fields", accuracy));
    }

    private static void count(Map<String, Integer> right, Map<String, Integer> seen, String field, String wanted,
            String got) {
        seen.merge(field, 1, Integer::sum);
        if (Objects.equals(wanted, got)) right.merge(field, 1, Integer::sum);
    }

    private static void write(Map<String, Object> result, SimpleMeterRegistry meters) throws IOException {
        var tokens = new LinkedHashMap<String, Long>();
        meters.find("devflow.ai.tokens").counters()
                .forEach(counter -> tokens.put(counter.getId().getTag("type"), (long) counter.count()));
        result.put("tokens", tokens);
        Path report = Path.of(System.getProperty("devflow.askEval.report"));
        Files.createDirectories(report.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(report.toFile(), result);
    }
}
