package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** The rules on the labelled questions. A question they leave open goes to the model; only a wrong answer fails. */
class AskQuestionSetTest {

    @Test
    void theRulesGiveNoWrongAnswer() {
        var questions = AskQuestions.all();
        var facts = AskQuestions.project().facts();
        int answered = 0;
        int open = 0;
        var wrong = new ArrayList<String>();
        for (var question : questions) {
            Interpretation read = QuestionRules.interpret(question.q(), question.before(), facts);
            if (read instanceof Interpretation.Unknown) {
                open++;
            } else if (AskQuestions.matches(question, read)) {
                answered++;
            } else {
                wrong.add(question.q() + " -> " + read);
            }
        }
        System.out.printf("Question set: %d questions, answered %d, open %d, wrong %d%n", questions.size(), answered,
                open, wrong.size());

        assertThat(questions).hasSizeGreaterThanOrEqualTo(60);
        assertThat(questions).extracting(AskQuestions.Question::lang).contains("vi", "en");
        assertThat(wrong).isEmpty();
    }
}
