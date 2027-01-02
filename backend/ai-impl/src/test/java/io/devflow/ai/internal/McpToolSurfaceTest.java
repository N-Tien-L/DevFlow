package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.api.TaskCiFailure;
import io.devflow.ai.api.TaskDetails;
import io.devflow.ai.internal.mcp.McpToolErrors;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * T-060 O3: the DevFlow MCP surface has exactly five tools, and {@code lookupTaskFailure} is a thin adapter over
 * {@link AiServiceApi#lookupTaskCiFailure} — required {@code workspaceId} and {@code taskId}, no Board probe,
 * {@code lookupCiFailure} untouched.
 */
@DisplayName("MCP tool surface: exactly five DevFlow tools")
class McpToolSurfaceTest {

    private final AiServiceApi aiService = mock(AiServiceApi.class);
    private McpToolConfig.DevflowMcpTools tools;
    private UUID userId;

    @BeforeEach
    void setUp() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        tools = new McpToolConfig.DevflowMcpTools(aiService, new AiActorProvider(),
                new McpToolErrors(beans.getBeanProvider(MeterRegistry.class)));
        userId = UUID.randomUUID();
        authenticate(userId);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("DevflowMcpTools declares exactly five @Tool methods")
    void devflowToolsDeclareExactlyFiveTools() {
        List<String> declared = Arrays.stream(McpToolConfig.DevflowMcpTools.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Tool.class))
                .map(Method::getName)
                .sorted()
                .toList();

        assertThat(declared).containsExactly("getMyTasks", "getTask", "lookupCiFailure", "lookupTaskFailure", "queryProject");
    }

    @Test
    @DisplayName("the published tool definitions are exactly the five DevFlow tools")
    void publishedToolDefinitionsAreTheFiveTools() {
        List<String> names = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tools).build()
                        .getToolCallbacks())
                .map(callback -> callback.getToolDefinition().name())
                .sorted()
                .toList();

        assertThat(names).containsExactly("getMyTasks", "getTask", "lookupCiFailure", "lookupTaskFailure", "queryProject");
    }

    @Test
    @DisplayName("lookupTaskFailure requires both arguments and delegates as the caller")
    void lookupTaskFailureRequiresBothArguments() {
        String schema = toolSchema("lookupTaskFailure");

        assertThat(schema).contains("\"workspaceId\"")
                .contains("\"taskId\"")
                .contains("\"required\"");
        assertThat(toolSchema("lookupCiFailure")).contains("\"workspaceId\"").contains("\"pipelineId\"");
    }

    @Test
    @DisplayName("lookupTaskFailure renders the exact attempt summary through McpToolText")
    void lookupTaskFailureRendersTheSummary() {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        when(aiService.lookupTaskCiFailure(userId, workspaceId, taskId)).thenReturn(failure(new CiFailureSummary(
                UUID.randomUUID().toString(), workspaceId, "987654321", 2, "org/api", "a".repeat(40),
                "- Cause\n- Fix", Instant.parse("2026-12-01T09:00:00Z")), null));

        String text = tools.lookupTaskFailure(workspaceId.toString(), taskId.toString());

        verify(aiService).lookupTaskCiFailure(userId, workspaceId, taskId);
        assertThat(text).startsWith("CI failure summary for run 987654321 (attempt 2) in org/api")
                .contains("- Cause\n- Fix");
    }

    @Test
    @DisplayName("lookupTaskFailure adds the evidence, or returns it alone when there is no summary")
    void lookupTaskFailureRendersTheEvidence() {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        when(aiService.lookupTaskCiFailure(userId, workspaceId, taskId))
                .thenReturn(failure(new CiFailureSummary(UUID.randomUUID().toString(), workspaceId, "987654321", 2,
                        "org/api", null, "- Cause", null), "- E1 [javac] src/A.java:3: broken"))
                .thenReturn(failure(null, "- E1 [javac] src/A.java:3: broken"));

        assertThat(tools.lookupTaskFailure(workspaceId.toString(), taskId.toString()))
                .isEqualTo("CI failure summary for run 987654321 (attempt 2) in org/api:\n- Cause\n\n"
                        + "- E1 [javac] src/A.java:3: broken");
        assertThat(tools.lookupTaskFailure(workspaceId.toString(), taskId.toString()))
                .isEqualTo("CI failure of run 987654321 (attempt 2) in org/api at commit " + "a".repeat(40)
                        + ". No summary is stored for it yet.\n\n- E1 [javac] src/A.java:3: broken");
    }

    private static TaskCiFailure failure(CiFailureSummary summary, String evidence) {
        return new TaskCiFailure("987654321", 2, "org/api", "a".repeat(40), summary, evidence);
    }

    @Test
    @DisplayName("lookupTaskFailure rejects malformed or missing ids as INVALID_INPUT without a service call")
    void lookupTaskFailureRejectsMalformedInput() {
        UUID workspaceId = UUID.randomUUID();

        assertThat(catchMessage(() -> tools.lookupTaskFailure("not-a-uuid", workspaceId.toString())))
                .isEqualTo("INVALID_INPUT: workspaceId must be a UUID.");
        assertThat(catchMessage(() -> tools.lookupTaskFailure(workspaceId.toString(), "not-a-uuid")))
                .isEqualTo("INVALID_INPUT: taskId must be a UUID.");
        assertThat(catchMessage(() -> tools.lookupTaskFailure(workspaceId.toString(), " ")))
                .isEqualTo("INVALID_INPUT: taskId is required.");
        assertThat(catchMessage(() -> tools.lookupTaskFailure(null, workspaceId.toString())))
                .isEqualTo("INVALID_INPUT: workspaceId is required.");
        verifyNoInteractions(aiService);
    }

    @Test
    @DisplayName("lookupTaskFailure fails closed with UNAVAILABLE when the read fails")
    void lookupTaskFailureFailsClosed() {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        when(aiService.lookupTaskCiFailure(any(), any(), any()))
                .thenThrow(new IllegalStateException("connection refused to 10.0.0.7:5432"));

        assertThat(catchMessage(() -> tools.lookupTaskFailure(workspaceId.toString(), taskId.toString())))
                .startsWith("UNAVAILABLE: ")
                .doesNotContain("10.0.0.7");
    }

    @Test
    @DisplayName("lookupTaskFailure needs no Board read: the service contract is the only dependency")
    void lookupTaskFailureNeverTouchesBoard() {
        UUID workspaceId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        when(aiService.lookupTaskCiFailure(userId, workspaceId, taskId)).thenThrow(
                io.devflow.ai.internal.exception.AiApiException.notFound("CI_SUMMARY_NOT_FOUND",
                        "No linked CI failure is recorded for this task in this workspace."));

        assertThat(catchMessage(() -> tools.lookupTaskFailure(workspaceId.toString(), taskId.toString())))
                .isEqualTo("NOT_FOUND: No linked CI failure is recorded for this task in this workspace.");
        verify(aiService).lookupTaskCiFailure(userId, workspaceId, taskId);
    }

    @Test
    @DisplayName("getTask passes the key on and keeps every failure coded")
    void getTaskDelegatesAsTheCaller() {
        UUID workspaceId = UUID.randomUUID();
        when(aiService.getTask(userId, workspaceId, "T-013")).thenReturn(new TaskDetails(UUID.randomUUID(), "T-013",
                "Title", "TODO", null, null, null, List.of(), "", false, List.of(), 0, List.of(), true, null));
        when(aiService.getTask(userId, workspaceId, "T-999")).thenThrow(
                io.devflow.ai.internal.exception.AiApiException.notFound("TASK_NOT_FOUND", "Fixed text."));

        assertThat(tools.getTask(workspaceId.toString(), "T-013")).startsWith("Task T-013 (");
        assertThat(catchMessage(() -> tools.getTask(workspaceId.toString(), "T-999")))
                .isEqualTo("NOT_FOUND: Fixed text.");
        assertThat(catchMessage(() -> tools.getTask("x", "T-013")))
                .isEqualTo("INVALID_INPUT: workspaceId must be a UUID.");
    }

    @Test
    @DisplayName("queryProject takes an optional time zone")
    void queryProjectPassesTheTimeZone() {
        UUID project = UUID.randomUUID();
        when(aiService.answerAgentQuestion(userId, project, "Due today?", "Asia/Ho_Chi_Minh")).thenReturn("None.");

        assertThat(tools.queryProject(project.toString(), "Due today?", "Asia/Ho_Chi_Minh")).isEqualTo("None.");
        assertThat(toolSchema("queryProject")).contains("\"timeZone\"")
                .containsPattern("\"required\"\\s*:\\s*\\[\\s*\"projectId\",\\s*\"question\"\\s*\\]");
    }

    private String toolSchema(String name) {
        return Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(tools).build().getToolCallbacks())
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow()
                .getToolDefinition()
                .inputSchema();
    }

    private static String catchMessage(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return org.assertj.core.api.Assertions.catchThrowable(call).getMessage();
    }

    private static void authenticate(UUID actorId) {
        AuthenticatedActor actor = () -> actorId;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of()));
    }
}
