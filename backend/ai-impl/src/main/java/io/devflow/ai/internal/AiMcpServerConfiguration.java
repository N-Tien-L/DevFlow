package io.devflow.ai.internal;

import io.devflow.ai.internal.McpToolConfig.DevflowMcpTools;
import io.devflow.ai.internal.mcp.McpContextPropagationConfig;
import io.devflow.ai.internal.mcp.McpSessionConfig;
import io.devflow.ai.internal.mcp.McpSseShutdown;
import org.springframework.ai.mcp.server.autoconfigure.McpServerAutoConfiguration;
import org.springframework.ai.mcp.server.autoconfigure.McpWebMvcServerAutoConfiguration;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Assembly for the MCP server of the split AI service. The monolith discovers these beans itself, so this class carries
 * no stereotype. The owner authenticates the caller and supplies the tools, because only it knows how to read the
 * other services for a caller without a session.
 */
@Import({McpContextPropagationConfig.class, McpSessionConfig.class, McpSseShutdown.class})
// Filters are created before Spring resolves placeholders by itself, and the session filter's paths are placeholders.
@ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class, McpWebMvcServerAutoConfiguration.class,
        McpServerAutoConfiguration.class})
public class AiMcpServerConfiguration {

    @Bean
    ToolCallbackProvider devflowMcpTools(DevflowMcpTools tools) {
        return new McpToolConfig().devflowMcpTools(tools);
    }
}
