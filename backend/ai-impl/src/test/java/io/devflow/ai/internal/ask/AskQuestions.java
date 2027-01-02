package io.devflow.ai.internal.ask;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** The labelled questions of {@code ask-questions.jsonl}, asked against {@link Sample#project()}. All names are invented. */
final class AskQuestions {

    /**
     * @param kind     LIST, CHANGES, JUDGEMENT, CHOICE, MISSING, or UNKNOWN for a question that is not about the project
     * @param filter   for LIST, written as in {@link Sample#filter}
     * @param previous for a follow-up: the filter of the answer before
     */
    record Question(String lang, String q, String kind, String filter, String previous, ProjectAnswer.Missing missing) {

        ProjectFilter expected() {
            return filter == null ? null : Sample.filter(filter);
        }

        ProjectFilter before() {
            return previous == null ? null : Sample.filter(previous);
        }
    }

    private AskQuestions() {
    }

    static Sample project() {
        Sample sample = Sample.project();
        sample.label("T-017", "Backend", "Thanh toán");
        sample.label("T-009", "front-end");
        return sample;
    }

    static List<Question> all() {
        var json = new ObjectMapper();
        try (var lines = new BufferedReader(new InputStreamReader(
                AskQuestions.class.getResourceAsStream("/ask-questions.jsonl"), StandardCharsets.UTF_8))) {
            return lines.lines().filter(line -> !line.isBlank()).map(line -> {
                try {
                    return json.readValue(line, Question.class);
                } catch (IOException invalid) {
                    throw new UncheckedIOException(invalid);
                }
            }).toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    static String kindOf(Interpretation read) {
        return switch (read) {
            case Interpretation.Filtered ignored -> "LIST";
            case Interpretation.Changes ignored -> "CHANGES";
            case Interpretation.Judgement ignored -> "JUDGEMENT";
            case Interpretation.Choose ignored -> "CHOICE";
            case Interpretation.Missing ignored -> "MISSING";
            case Interpretation.Unknown ignored -> "UNKNOWN";
        };
    }

    static boolean matches(Question question, Interpretation read) {
        if (!question.kind().equals(kindOf(read))) return false;
        if (read instanceof Interpretation.Filtered found) return found.filter().equals(question.expected());
        if (read instanceof Interpretation.Missing missing) return missing.what() == question.missing();
        return true;
    }
}
