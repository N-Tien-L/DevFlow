package io.devflow.ai.internal;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.ProjectQueryRequest;
import io.devflow.ai.internal.mcp.McpToolErrors;
import io.devflow.ai.internal.security.AiActorProvider;
import java.util.UUID;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

/**
 * MCP server adapter (ARCHITECTURE.md Section 5): exposes the AI service's capabilities
 * to AI coding agents (Cursor, Claude Code) over the MCP protocol — the product's most
 * distinctive feature (PRODUCT_SPEC.md Section 4).
 *
 * <p>This is a THIN adapter: every MCP tool delegates to {@link AiServiceApi}. It must
 * never reimplement AI logic (PRODUCT_SPEC.md Section 9).
 *
 * <p>The Spring AI MCP Server starter auto-configures the SSE endpoint (/sse) and
 * publishes every {@link ToolCallbackProvider} bean as MCP tools.
 *
 * <p>TODO(PRODUCT_SPEC Section 5.2c): add the remaining tools — "what am I working on"
 * (current task, due date, relevant context) and richer project queries.
 */
@Configuration
public class McpToolConfig {

    @Bean
    public ToolCallbackProvider devflowMcpTools(DevflowMcpTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }

    /** MCP tool surface. One method = one tool visible to AI coding agents. */
    @Component
    public static class DevflowMcpTools {

        private final AiServiceApi aiService;
        private final AiActorProvider actorProvider;
        private final McpToolErrors errors;

        public DevflowMcpTools(AiServiceApi aiService, AiActorProvider actorProvider, McpToolErrors errors) {
            this.aiService = aiService;
            this.actorProvider = actorProvider;
            this.errors = errors;
        }

        @Tool(description = "Ask a natural-language question about one DevFlow project (workspace) you belong "
                + "to, answered from its board, e.g. 'how many tasks are left this sprint?' or 'who owns the "
                + "login task?'. Errors start with a code: UNAUTHENTICATED, FORBIDDEN, INVALID_INPUT, "
                + "RATE_LIMITED or UNAVAILABLE.")
        public String queryProject(
                @ToolParam(description = "Workspace (project) UUID") String projectId,
                @ToolParam(description = "Natural-language question, at most "
                        + ProjectQueryRequest.MAX_QUESTION_LENGTH + " characters") String question) {
            // The caller is the PAT owner, visible here through the propagated SecurityContext (design D1);
            // answerProjectQuery checks workspace membership and the per-user AI rate limit.
            return errors.call("queryProject", () -> aiService.answerProjectQuery(
                    actorProvider.requireUserId(), uuid("projectId", projectId), question).answer());
        }

        @Tool(description = "Look up a CI/CD pipeline failure and get a short summary of "
                + "the likely cause, e.g. right after a push fails CI")
        public String lookupCiFailure(@ToolParam(description = "Pipeline run id") String pipelineId) {
            return errors.call("lookupCiFailure", () -> aiService.summarizeCiFailure(pipelineId));
        }

        private static UUID uuid(String name, String value) {
            if (value == null || value.isBlank()) {
                throw McpToolErrors.invalidInput(name + " is required.");
            }
            try {
                return UUID.fromString(value.strip());
            } catch (IllegalArgumentException notUuid) {
                throw McpToolErrors.invalidInput(name + " must be a UUID.");
            }
        }
    }
}
