package io.devflow.ai.internal.qa;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.api.ChatTurn;
import java.util.List;
import org.junit.jupiter.api.Test;

class PreviousTurnsTest {

    private static final String DRAFT = "- a step of the draft\n".repeat(40) + "- the last step";

    @Test
    void theDraftOfAChangeArrivesWholeAndIsTheNewestTurn() {
        var kept = PreviousTurns.newest(List.of(new ChatTurn("one", "1"), new ChatTurn("two", "2"),
                new ChatTurn("three", DRAFT)));

        var turns = PreviousTurns.withRevision(kept, new ChatTurn("change it", DRAFT));

        assertThat(turns).extracting(ChatTurn::question).containsExactly("two", "three", "change it");
        assertThat(turns.get(1).answer().length()).isLessThanOrEqualTo(PreviousTurns.MAX_ANSWER_CHARS);
        assertThat(turns.getLast().answer()).endsWith("the last step");
    }

    @Test
    void aChangeCountsWithoutHistoryAndHasALimit() {
        assertThat(PreviousTurns.withRevision(List.of(), new ChatTurn("change it", "x".repeat(5_000))))
                .singleElement().satisfies(turn -> assertThat(turn.answer().length())
                        .isLessThanOrEqualTo(PreviousTurns.MAX_DRAFT_CHARS));
        assertThat(PreviousTurns.withRevision(List.of(), null)).isEmpty();
        assertThat(PreviousTurns.withRevision(List.of(), new ChatTurn(" ", "draft"))).isEmpty();
    }
}
