package io.devflow.ai.internal.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.support.TestActors;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(classes = TestAiApplication.class, properties = {
        "devflow.ai.rate-limit.capacity=3",
        "devflow.ai.rate-limit.period=1h"
})
@AutoConfigureMockMvc
@RecordApplicationEvents
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("POST /api/v1/ai/board-drafts (deterministic fallback mode)")
class BoardDraftApiIntegrationTest {

    private static final String PATH = "/api/v1/ai/board-drafts";
    private static final String BRIEF_CANARY = "PROJECT-BRIEF-CANARY-6192";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TestMembershipDirectory membershipDirectory;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private ApplicationEvents events;

    private UUID userId;
    private UUID workspaceId;

    @BeforeEach
    void signInMember() {
        userId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        membershipDirectory.addMember(userId, workspaceId);
        TestActors.signIn(userId);
    }

    @AfterEach
    void signOut() {
        TestActors.signOut();
    }

    @Test
    @DisplayName("returns a valid board draft for a terse brief without creating any boards or logging brief/userId")
    void returnsValidDraftWithoutPersistingAnything(CapturedOutput output) throws Exception {
        double before = draftRequests("success");

        request(workspaceId, "Todo app " + BRIEF_CANARY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspaceId").value(workspaceId.toString()))
                .andExpect(jsonPath("$.boardName").isNotEmpty())
                .andExpect(jsonPath("$.sourceDescriptionSummary").isNotEmpty())
                .andExpect(jsonPath("$.columns", hasSize(4)))
                .andExpect(jsonPath("$.columns[0].statusCategory").value("TODO"))
                .andExpect(jsonPath("$.columns[1].statusCategory").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.columns[2].statusCategory").value("IN_REVIEW"))
                .andExpect(jsonPath("$.columns[3].statusCategory").value("DONE"))
                .andExpect(jsonPath("$.tasks", hasSize(4)))
                .andExpect(jsonPath("$.tasks[0].columnIndex").value(0))
                .andExpect(jsonPath("$.tasks[0].priority").value("HIGH"))
                .andExpect(jsonPath("$.tasks[0].checklist", hasSize(2)));

        assertThat(draftRequests("success")).isEqualTo(before + 1);
        assertThat(meterRegistry.timer("devflow.ai.request.latency", "feature", "board_draft", "result", "success")
                .count()).isGreaterThanOrEqualTo(1);
        // Only the read-only membership check event is published; zero board/task creation events.
        assertThat(events.stream(DevFlowEvent.class))
                .allMatch(WorkspaceMembershipCheckRequestedEvent.class::isInstance)
                .hasSize(1);
        assertThat(output).doesNotContain(BRIEF_CANARY, userId.toString());
    }

    @Test
    @DisplayName("rejects blank, missing workspaceId, and >4000 char description with 400")
    void rejectsInvalidInputs() throws Exception {
        request(workspaceId, "   ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.description").exists());

        request(workspaceId, "x".repeat(4001))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.description").exists());

        request(null, "Todo app")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.workspaceId").exists());

        request(workspaceId, "<script>alert(1)</script>")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    @DisplayName("maps unplannable deterministic response to 400 AI_DESCRIPTION_UNPLANNABLE")
    void unplannableReturns400() throws Exception {
        request(workspaceId, DeterministicBoardDraftResponder.UNPLANNABLE_MARKER)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("AI_DESCRIPTION_UNPLANNABLE"))
                .andExpect(jsonPath("$.detail").isNotEmpty());
    }

    @Test
    @DisplayName("accepts a member time zone and rejects an unknown one with 400 INVALID_TIME_ZONE")
    void acceptsTimeZoneAndRejectsUnknown() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspaceId);
        body.put("description", "Todo app");
        body.put("timeZone", "Asia/Ho_Chi_Minh");
        mockMvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());

        body.put("timeZone", "Not/AZone");
        mockMvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_TIME_ZONE"));
    }

    @Test
    @DisplayName("requires authentication (401) and denies foreign workspace (403) before any model call")
    void enforcesAuthAndWorkspaceMembership() throws Exception {
        double before = draftRequests("success");

        request(UUID.randomUUID(), "Internal CRM")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));
        assertThat(draftRequests("success")).isEqualTo(before);

        TestActors.signOut();
        request(workspaceId, "Internal CRM")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    @DisplayName("rate limits per user with Retry-After and records board_draft rate-limit metric")
    void rateLimitsPerUser() throws Exception {
        for (int i = 0; i < 3; i++) {
            request(workspaceId, "Project brief " + i).andExpect(status().isOk());
        }

        request(workspaceId, "One too many")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"));

        assertThat(meterRegistry.counter("devflow.ai.rate_limited", "feature", "board_draft").count())
                .isGreaterThanOrEqualTo(1);
    }

    private ResultActions request(UUID workspace, String description) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace);
        body.put("description", description);
        return mockMvc.perform(post(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private double draftRequests(String result) {
        return meterRegistry.counter("devflow.ai.requests", "feature", "board_draft", "result", result).count();
    }
}
