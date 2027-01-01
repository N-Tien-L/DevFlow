package io.devflow.ai.internal.ask;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

/** With `devflow.ai.risk-labels.enabled=false` the route is 404 and the panel shows no risks. */
@SpringBootTest(classes = TestAiApplication.class, properties = "devflow.ai.project-ask.enabled=true")
@AutoConfigureMockMvc
class DeadlineRiskLabelOffApiIntegrationTest {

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

    @BeforeEach
    void setUp() {
        boardDirectory.clear();
        gitDirectory.clear();
        userId = UUID.randomUUID();
        workspaceId = UUID.randomUUID();
        UUID boardId = UUID.randomUUID();
        membershipDirectory.addMember(userId, workspaceId);
        boardDirectory.setProjectFacts(workspaceId, new ProjectFacts(1,
                List.of(new ProjectFacts.Board(boardId, "Shop")), List.of(),
                List.of(new ProjectFacts.Task(UUID.randomUUID(), "T-1", "Checkout", boardId, "IN_PROGRESS",
                        List.of(), Instant.now().minus(Duration.ofHours(3)), "HIGH", 8, null, null, List.of(),
                        List.of())),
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
    void offTheRouteIs404AndThePanelHasNoRisks() throws Exception {
        mockMvc.perform(get("/api/v1/ai/features"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riskLabels").value(false));

        mockMvc.perform(get("/api/v1/ai/deadline-risks").param("workspaceId", workspaceId.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AI_FEATURE_DISABLED"));

        mockMvc.perform(get("/api/v1/ai/project-home").param("workspaceId", workspaceId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.atRisk").value(0))
                .andExpect(jsonPath("$.atRiskTasks").isEmpty());
    }
}
