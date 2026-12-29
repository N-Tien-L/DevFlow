package io.devflow.ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-060 D2/D3: a checklist proposal is 1-10 items of 1-255 characters after trimming, and it is only a proposal
 * (the AI module never writes checklist rows).
 */
class AiChecklistProposalTest {

    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();

    @Test
    @DisplayName("a proposal inside the caps is accepted and echoes its identifiers")
    void validProposalIsAccepted() {
        AiChecklistProposal proposal = new AiChecklistProposal(WORKSPACE, TASK, List.of("Run the tests"));

        assertEquals(WORKSPACE, proposal.workspaceId());
        assertEquals(TASK, proposal.taskId());
        assertEquals(List.of("Run the tests"), proposal.items());
    }

    @Test
    @DisplayName("items are trimmed before the length rule is applied")
    void itemsAreTrimmed() {
        assertEquals(List.of("Run the tests"),
                new AiChecklistProposal(WORKSPACE, TASK, List.of("  Run the tests  ")).items());
        assertEquals(255, new AiChecklistProposal(WORKSPACE, TASK, List.of("  " + "x".repeat(255) + "  "))
                .items().getFirst().length());
    }

    @Test
    @DisplayName("1-10 items are accepted")
    void itemCountIsBounded() {
        assertEquals(1, new AiChecklistProposal(WORKSPACE, TASK, List.of("one")).items().size());
        assertEquals(10, new AiChecklistProposal(WORKSPACE, TASK,
                List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10")).items().size());

        assertThrows(IllegalArgumentException.class, () -> new AiChecklistProposal(WORKSPACE, TASK, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AiChecklistProposal(WORKSPACE, TASK, null));
        assertThrows(IllegalArgumentException.class, () -> new AiChecklistProposal(WORKSPACE, TASK,
                List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11")));
    }

    @Test
    @DisplayName("each item is 1-255 characters after trimming")
    void itemLengthIsBounded() {
        assertThrows(IllegalArgumentException.class,
                () -> new AiChecklistProposal(WORKSPACE, TASK, List.of("x".repeat(256))));
        assertThrows(IllegalArgumentException.class,
                () -> new AiChecklistProposal(WORKSPACE, TASK, List.of("   ")));
        assertThrows(IllegalArgumentException.class,
                () -> new AiChecklistProposal(WORKSPACE, TASK, java.util.Arrays.asList("ok", null)));
    }

    @Test
    @DisplayName("identifiers are mandatory")
    void identifiersAreMandatory() {
        assertThrows(NullPointerException.class,
                () -> new AiChecklistProposal(null, TASK, List.of("one")));
        assertThrows(NullPointerException.class,
                () -> new AiChecklistProposal(WORKSPACE, null, List.of("one")));
    }

    @Test
    @DisplayName("the item list is copied and immutable")
    void itemsAreCopiedAndImmutable() {
        List<String> items = new ArrayList<>(List.of("one"));
        AiChecklistProposal proposal = new AiChecklistProposal(WORKSPACE, TASK, items);

        items.add("two");

        assertEquals(List.of("one"), proposal.items());
        assertThrows(UnsupportedOperationException.class, () -> proposal.items().add("nope"));
    }
}
