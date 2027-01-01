package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.support.TestActors;
import io.devflow.ai.internal.support.TestBoardDirectory;
import io.devflow.ai.internal.support.TestGitCiDirectory;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.devflow.board.api.ProjectFacts;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

/** `GET /api/v1/ai/deadline-risks`: 403, 404, 429 and the labels of the panel and the board. */
@SpringBootTest(classes = TestAiApplication.class, properties = {
        "devflow.ai.risk-labels.enabled=true",
        "devflow.ai.project-ask.enabled=true"
})
@AutoConfigureMockMvc
class DeadlineRiskLabelApiIntegrationTest {

    private static final String PATH = "/api/v1/ai/deadline-risks";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TestMembershipDirectory membershipDirectory;

    @Autowired
    private TestBoardDirectory boardDirectory;

    @Autowired
    private TestGitCiDirectory gitDirectory;

    private UUID userId;
    private UUID workspaceId;
    private UUID boardId;
    private UUID taskId;

    @BeforeEach
    void setUp() {
        boardDirectory.clear();
        gitDirectory.clear();
        userId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        boardId = UUID.randomUUID();
        taskId = UUID.randomUUID();
        membershipDirectory.addMember(userId, workspaceId);
        boardDirectory.setProjectFacts(workspaceId, new ProjectFacts(1,
                List.of(new ProjectFacts.Board(boardId, "Shop")), List.of(),
                List.of(new ProjectFacts.Task(taskId, "T-1", "Checkout", boardId, "IN_PROGRESS", List.of(),
                        Instant.now().minus(Duration.ofHours(3)), "HIGH", 8, null, null, List.of(), List.of())),
                List.of()));
        TestActors.signIn(userId);
    }

    @AfterEach
    void tearDown() {
        TestActors.signOut();
        boardDirectory.clear();
        gitDirectory.clear();
    }

    @Test
    void returnsTheLabelsOfAMemberAndTheFeatureIsOn() throws Exception {
        mockMvc.perform(get("/api/v1/ai/features"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riskLabels").value(true));

        mockMvc.perform(get(PATH).param("workspaceId", workspaceId.toString())
                        .param("boardId", boardId.toString()).param("timeZone", "Asia/Ho_Chi_Minh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gitKnown").value(true))
                .andExpect(jsonPath("$.items[0].taskId").value(taskId.toString()))
                .andExpect(jsonPath("$.items[0].severity").value("HIGH"))
                .andExpect(jsonPath("$.items[0].reasons[0].code").value("OVERDUE"))
                .andExpect(jsonPath("$.items[0].reasons[0].hours").value(3));

        mockMvc.perform(get("/api/v1/ai/project-home").param("workspaceId", workspaceId.toString())
                        .param("timeZone", "Asia/Ho_Chi_Minh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.atRisk").value(1))
                .andExpect(jsonPath("$.atRiskTasks[0].key").value("T-1"))
                .andExpect(jsonPath("$.atRiskTasks[0].severity").value("HIGH"))
                .andExpect(jsonPath("$.atRiskTasks[0].reasons[0].code").value("OVERDUE"));
    }

    @Test
    void anOutsiderGets403AndNoProjectDataIsRead() throws Exception {
        UUID outsider = UUID.randomUUID();
        TestActors.signIn(outsider);
        int readsBefore = boardDirectory.projectFactReads();

        mockMvc.perform(get(PATH).param("workspaceId", workspaceId.toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("WORKSPACE_ACCESS_DENIED"));

        assertThat(boardDirectory.projectFactReads()).isEqualTo(readsBefore);
    }

    @Test
    void aBoardOfAnotherWorkspaceIs404() throws Exception {
        mockMvc.perform(get(PATH).param("workspaceId", workspaceId.toString())
                        .param("boardId", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOARD_NOT_FOUND"));
    }

    @Test
    void tooManyLabelRequestsAre429WithRetryAfterAndThePanelStillWorks() throws Exception {
        for (int i = 0; i < 60; i++) {
            mockMvc.perform(get(PATH).param("workspaceId", workspaceId.toString()))
                    .andExpect(status().isOk());
        }

        mockMvc.perform(get(PATH).param("workspaceId", workspaceId.toString()))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"));
        mockMvc.perform(get("/api/v1/ai/project-home").param("workspaceId", workspaceId.toString()))
                .andExpect(status().isOk());
    }
}
