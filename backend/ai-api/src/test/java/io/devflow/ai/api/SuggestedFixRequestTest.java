package io.devflow.ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-060 D3/O5: the optional {@code pipelineId} of a suggested-fix request is absent when null or blank, and an
 * over-cap value is rejected instead of silently truncated.
 */
class SuggestedFixRequestTest {

    @Test
    @DisplayName("null pipelineId means omitted")
    void nullPipelineIdIsOmitted() {
        assertNull(new SuggestedFixRequest(null).pipelineId());
    }

    @Test
    @DisplayName("blank pipelineId means omitted")
    void blankPipelineIdIsOmitted() {
        assertNull(new SuggestedFixRequest("   ").pipelineId());
        assertNull(new SuggestedFixRequest("").pipelineId());
    }

    @Test
    @DisplayName("a pipelineId at the 255-character cap is accepted")
    void pipelineIdAtTheCapIsAccepted() {
        String atCap = "p".repeat(SuggestedFixRequest.MAX_PIPELINE_ID_LENGTH);

        assertEquals(atCap, new SuggestedFixRequest(atCap).pipelineId());
    }

    @Test
    @DisplayName("a pipelineId over the 255-character cap is rejected, never truncated")
    void pipelineIdOverTheCapIsRejected() {
        String overCap = "p".repeat(SuggestedFixRequest.MAX_PIPELINE_ID_LENGTH + 1);

        IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> new SuggestedFixRequest(overCap));

        assertEquals("pipelineId must not exceed 255 characters.", failure.getMessage());
    }

    @Test
    @DisplayName("the cap constant matches the ai_ci_summaries.pipeline_id column")
    void capMatchesTheStoredColumn() {
        assertEquals(255, SuggestedFixRequest.MAX_PIPELINE_ID_LENGTH);
    }
}
