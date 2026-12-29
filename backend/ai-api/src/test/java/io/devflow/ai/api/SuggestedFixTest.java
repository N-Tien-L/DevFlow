package io.devflow.ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-060 D3: a structured remediation is capped per field and an answer outside the caps is rejected rather than
 * truncated, so no partial remediation ever reaches a client.
 */
class SuggestedFixTest {

    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID TASK = UUID.randomUUID();

    @Test
    @DisplayName("a remediation inside every cap is accepted and echoes its identifiers")
    void validRemediationIsAccepted() {
        SuggestedFix fix = fix("Summary", List.of("Step one"), "diff --git a b", SuggestedFixConfidence.HIGH,
                List.of("Caveat"));

        assertEquals(WORKSPACE, fix.workspaceId());
        assertEquals(TASK, fix.taskId());
        assertEquals("pipe-1", fix.pipelineId());
        assertEquals("987654321", fix.providerRunId());
        assertEquals(2, fix.runAttempt());
        assertEquals("Summary", fix.summary());
        assertEquals(List.of("Step one"), fix.steps());
        assertEquals("diff --git a b", fix.diff());
        assertEquals(SuggestedFixConfidence.HIGH, fix.confidence());
        assertEquals(List.of("Caveat"), fix.caveats());
    }

    @Test
    @DisplayName("the optional diff may be null and absent caveats normalize to an empty list")
    void optionalFieldsMayBeNull() {
        SuggestedFix fix = new SuggestedFix(WORKSPACE, TASK, "pipe-1", null, null, "Summary", List.of("Step"),
                null, SuggestedFixConfidence.LOW, null);

        assertNull(fix.diff());
        assertEquals(List.of(), fix.caveats());
        assertNull(fix.providerRunId());
        assertNull(fix.runAttempt());
    }

    @Test
    @DisplayName("an empty caveat list is allowed")
    void emptyCaveatsAreAllowed() {
        assertEquals(List.of(), fix("Summary", List.of("Step"), null, SuggestedFixConfidence.MEDIUM, List.of())
                .caveats());
    }

    @Test
    @DisplayName("identifiers are mandatory")
    void identifiersAreMandatory() {
        assertThrows(NullPointerException.class,
                () -> new SuggestedFix(null, TASK, "pipe-1", null, null, "Summary", List.of("Step"), null,
                        SuggestedFixConfidence.LOW, null));
        assertThrows(NullPointerException.class,
                () -> new SuggestedFix(WORKSPACE, null, "pipe-1", null, null, "Summary", List.of("Step"), null,
                        SuggestedFixConfidence.LOW, null));
    }

    @Test
    @DisplayName("pipelineId is mandatory and at most 255 characters")
    void pipelineIdIsMandatoryAndCapped() {
        assertThrows(IllegalArgumentException.class, () -> fixWithPipelineId(null));
        assertThrows(IllegalArgumentException.class, () -> fixWithPipelineId("   "));
        assertEquals(255, fixWithPipelineId("p".repeat(255)).pipelineId().length());
        assertThrows(IllegalArgumentException.class, () -> fixWithPipelineId("p".repeat(256)));
    }

    @Test
    @DisplayName("summary must be non-blank and at most 600 characters")
    void summaryIsBounded() {
        assertEquals(600, fix("s".repeat(600), List.of("Step"), null, SuggestedFixConfidence.LOW, null)
                .summary().length());
        assertThrows(IllegalArgumentException.class,
                () -> fix("s".repeat(601), List.of("Step"), null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix("  ", List.of("Step"), null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix(null, List.of("Step"), null, SuggestedFixConfidence.LOW, null));
    }

    @Test
    @DisplayName("steps are 1-8 non-blank items of at most 300 characters")
    void stepsAreBounded() {
        assertEquals(1, fix("Summary", List.of("only"), null, SuggestedFixConfidence.LOW, null).steps().size());
        assertEquals(8, fix("Summary", eightSteps(), null, SuggestedFixConfidence.LOW, null).steps().size());
        assertEquals(300, fix("Summary", List.of("x".repeat(300)), null, SuggestedFixConfidence.LOW, null)
                .steps().getFirst().length());

        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of(), null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", null, null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", nineSteps(), null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("  "), null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("x".repeat(301)), null, SuggestedFixConfidence.LOW, null));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", java.util.Arrays.asList("fine", null), null, SuggestedFixConfidence.LOW, null));
    }

    @Test
    @DisplayName("diff is nullable and at most 20000 characters")
    void diffIsBounded() {
        assertEquals(20_000, fix("Summary", List.of("Step"), "d".repeat(20_000), SuggestedFixConfidence.LOW, null)
                .diff().length());
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("Step"), "d".repeat(20_001), SuggestedFixConfidence.LOW, null));
    }

    @Test
    @DisplayName("confidence is mandatory")
    void confidenceIsMandatory() {
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("Step"), null, null, null));
    }

    @Test
    @DisplayName("caveats are 0-5 non-blank items of at most 200 characters")
    void caveatsAreBounded() {
        assertEquals(5, fix("Summary", List.of("Step"), null, SuggestedFixConfidence.LOW, List.of("a", "b", "c", "d",
                "e")).caveats().size());
        assertEquals(200, fix("Summary", List.of("Step"), null, SuggestedFixConfidence.LOW,
                List.of("c".repeat(200))).caveats().getFirst().length());

        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("Step"), null, SuggestedFixConfidence.LOW,
                        List.of("a", "b", "c", "d", "e", "f")));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("Step"), null, SuggestedFixConfidence.LOW,
                        List.of("c".repeat(201))));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("Step"), null, SuggestedFixConfidence.LOW, List.of(" ")));
        assertThrows(IllegalArgumentException.class,
                () -> fix("Summary", List.of("Step"), null, SuggestedFixConfidence.LOW,
                        java.util.Arrays.asList("ok", null)));
    }

    @Test
    @DisplayName("step and caveat lists are copied, so later mutation cannot change a remediation")
    void listsAreCopiedAndImmutable() {
        List<String> steps = new ArrayList<>(List.of("Step one", "Step two"));
        List<String> caveats = new ArrayList<>(List.of("Caveat"));
        SuggestedFix fix = new SuggestedFix(WORKSPACE, TASK, "pipe-1", null, null, "Summary", steps, null,
                SuggestedFixConfidence.LOW, caveats);

        steps.add("Step three");
        caveats.add("Another caveat");

        assertEquals(List.of("Step one", "Step two"), fix.steps());
        assertEquals(List.of("Caveat"), fix.caveats());
        assertNotSame(steps, fix.steps());
        assertThrows(UnsupportedOperationException.class, () -> fix.steps().add("nope"));
        assertThrows(UnsupportedOperationException.class, () -> fix.caveats().add("nope"));
    }

    @Test
    @DisplayName("confidence declares exactly the three display values")
    void confidenceValues() {
        assertEquals(List.of("LOW", "MEDIUM", "HIGH"),
                java.util.Arrays.stream(SuggestedFixConfidence.values()).map(Enum::name).toList());
        assertTrue(SuggestedFixConfidence.valueOf("MEDIUM") == SuggestedFixConfidence.MEDIUM);
    }

    private static SuggestedFix fixWithPipelineId(String pipelineId) {
        return new SuggestedFix(WORKSPACE, TASK, pipelineId, null, null, "Summary", List.of("Step"), null,
                SuggestedFixConfidence.LOW, null);
    }

    private static SuggestedFix fix(String summary, List<String> steps, String diff,
            SuggestedFixConfidence confidence, List<String> caveats) {
        return new SuggestedFix(WORKSPACE, TASK, "pipe-1", "987654321", 2, summary, steps, diff, confidence, caveats);
    }

    private static List<String> eightSteps() {
        return List.of("1", "2", "3", "4", "5", "6", "7", "8");
    }

    private static List<String> nineSteps() {
        return List.of("1", "2", "3", "4", "5", "6", "7", "8", "9");
    }
}
