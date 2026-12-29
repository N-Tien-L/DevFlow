package io.devflow.ai.internal.qa;

import io.devflow.ai.api.ChatTurn;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.PromptDefense;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Cuts the turns that a client sent to what a prompt may hold. A client can invent them, so they stay untrusted. */
final class PreviousTurns {

    static final int MAX_TURNS = 3;
    static final int MAX_QUESTION_CHARS = 300;
    static final int MAX_ANSWER_CHARS = 400;

    private PreviousTurns() {
    }

    /** The newest usable turns, oldest first. A turn without a question or an answer is left out. */
    static List<ChatTurn> newest(List<ChatTurn> sent) {
        List<ChatTurn> kept = new ArrayList<>(MAX_TURNS);
        for (int i = sent == null ? -1 : sent.size() - 1; i >= 0 && kept.size() < MAX_TURNS; i--) {
            ChatTurn turn = sent.get(i);
            String question = turn == null ? "" : cut(turn.question(), MAX_QUESTION_CHARS);
            String answer = turn == null ? "" : cut(turn.answer(), MAX_ANSWER_CHARS);
            if (!question.isEmpty() && !answer.isEmpty()) {
                kept.add(new ChatTurn(question, answer));
            }
        }
        Collections.reverse(kept);
        return kept;
    }

    /** Text of the conversation block, or empty without turns. */
    static String render(List<ChatTurn> turns) {
        StringBuilder text = new StringBuilder();
        for (ChatTurn turn : turns) {
            text.append(text.isEmpty() ? "" : "\n")
                    .append("Asked: ").append(PromptDefense.protectProse(turn.question()))
                    .append("\nAnswered: ").append(PromptDefense.protectProse(turn.answer()));
        }
        return text.toString();
    }

    private static String cut(String text, int maxChars) {
        String cleaned = PromptDefense.stripInvisibleAndControl(text).strip();
        return cleaned.length() <= maxChars ? cleaned : AiTextSanitizer.truncate(cleaned, maxChars).strip();
    }
}
