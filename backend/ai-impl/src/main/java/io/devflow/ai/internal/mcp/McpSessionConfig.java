package io.devflow.ai.internal.mcp;

import io.devflow.ai.internal.config.AiProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Session binding for the MCP SSE transport (T-035, design D2). The paths come from the Spring AI MCP server
 * properties (the same values the transport uses), not from the Auth module's internal path list.
 */
@Configuration(proxyBeanMethods = false)
public class McpSessionConfig {

    @Bean
    public McpSessionRegistry mcpSessionRegistry(AiProperties properties,
            ObjectProvider<MeterRegistry> meterRegistry) {
        return new McpSessionRegistry(properties.getMcp().getMaxSessions(),
                properties.getMcp().getMaxSessionsPerUser(), properties.getMcp().getSessionIdleTtl(),
                meterRegistry.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean
    public FilterRegistrationBean<McpSessionOwnershipFilter> mcpSessionOwnershipFilter(
            McpSessionRegistry registry,
            @Value("${spring.ai.mcp.server.sse-endpoint:/sse}") String sseEndpoint,
            @Value("${spring.ai.mcp.server.sse-message-endpoint:/mcp/message}") String messageEndpoint) {
        FilterRegistrationBean<McpSessionOwnershipFilter> registration = new FilterRegistrationBean<>(
                new McpSessionOwnershipFilter(sseEndpoint, messageEndpoint, registry));
        registration.addUrlPatterns(sseEndpoint, messageEndpoint);
        // After Spring Security (DEFAULT_FILTER_ORDER), which authenticates the personal access token.
        registration.setOrder(SecurityProperties.DEFAULT_FILTER_ORDER + 10);
        return registration;
    }
}
