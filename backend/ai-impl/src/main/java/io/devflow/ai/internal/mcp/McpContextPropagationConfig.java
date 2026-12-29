package io.devflow.ai.internal.mcp;

import io.micrometer.context.ContextRegistry;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Hooks;

/**
 * Turns on Reactor's automatic context propagation and registers {@link SecurityContextThreadLocalAccessor}, so
 * MCP tools (run by the SDK on {@code boundedElastic}) see the PAT owner that the auth filter authenticated on the
 * request thread (T-035, design D1). JVM-global: it also applies to any other Reactor pipeline in the app.
 */
@Configuration(proxyBeanMethods = false)
public class McpContextPropagationConfig {

    public McpContextPropagationConfig() {
        ContextRegistry.getInstance().registerThreadLocalAccessor(new SecurityContextThreadLocalAccessor());
        Hooks.enableAutomaticContextPropagation();
    }
}
