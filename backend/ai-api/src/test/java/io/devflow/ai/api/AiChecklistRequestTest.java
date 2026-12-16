package io.devflow.ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-060 D3/O5: the optional {@code pipelineId} of an AI checklist request is absent when null or blank, and an
 * over-cap value is rejected instead of silently truncated.
 */
class AiChecklistRequestTest {

    @Test
    @DisplayName("null and blank pipelineId mean omitted")
    void nullAndBlankPipelineIdAreOmitted() {
        assertNull(new AiChecklistRequest(null).pipelineId());
        assertNull(new AiChecklistRequest("  ").pipelineId());
    }

    @Test
    @DisplayName("a pipelineId at the 255-character cap is accepted")
    void pipelineIdAtTheCapIsAccepted() {
        String atCap = "p".repeat(AiChecklistRequest.MAX_PIPELINE_ID_LENGTH);

        assertEquals(atCap, new AiChecklistRequest(atCap).pipelineId());
    }

    @Test
    @DisplayName("a pipelineId over the 255-character cap is rejected, never truncated")
    void pipelineIdOverTheCapIsRejected() {
        String overCap = "p".repeat(AiChecklistRequest.MAX_PIPELINE_ID_LENGTH + 1);

        IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> new AiChecklistRequest(overCap));

        assertEquals("pipelineId must not exceed 255 characters.", failure.getMessage());
    }
}
