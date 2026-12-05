package io.devflow.ai.internal.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.internal.McpToolConfig;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.common.security.AuthenticatedActor;
import io.micrometer.core.instrument.MeterRegistry;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * T-035 D1: how a tool sees (or does not see) its caller when the MCP SDK runs it off the request thread.
 */
class McpToolIdentityTest {

    private static Scheduler pool;

    private final AiServiceApi aiService = mock(AiServiceApi.class);

    @BeforeAll
    static void enablePropagation() {
        new McpContextPropagationConfig();
        pool = Schedulers.newSingle("mcp-tool-test");
    }

    @AfterAll
    static void disposePool() {
        pool.dispose();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void toolWithNoCallerFailsClosedWithUnauthenticated() {
        McpServerFeatures.SyncToolSpecification queryProject = syncTool("queryProject");
        McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
        Map<String, Object> arguments = Map.of("projectId", UUID.randomUUID().toString(), "question", "How many?");

        // What the SDK (0.10.0, AsyncToolSpecification.fromSync) does with every sync tool.
        McpSchema.CallToolResult result = Mono.fromCallable(() -> queryProject.call().apply(exchange, arguments))
                .subscribeOn(Schedulers.boundedElastic())
                .block();

        assertThat(result).isNotNull();
        assertThat(result.isError()).as(String.valueOf(result)).isTrue();
        assertThat(((McpSchema.TextContent) result.content().get(0)).text()).startsWith("UNAUTHENTICATED: ");
        verifyNoInteractions(aiService);
    }

    @Test
    void pooledThreadHoldsNoCallerAfterACall() throws Exception {
        UUID alice = UUID.randomUUID();
        authenticate(alice);
        AtomicReference<Authentication> seenDuringCall = new AtomicReference<>();

        Mono.fromRunnable(() -> seenDuringCall.set(SecurityContextHolder.getContext().getAuthentication()))
                .subscribeOn(pool)
                .block();
        SecurityContextHolder.clearContext();

        CompletableFuture<Authentication> seenAfterwards = new CompletableFuture<>();
        pool.schedule(() -> seenAfterwards.complete(SecurityContextHolder.getContext().getAuthentication()));

        assertThat(((AuthenticatedActor) seenDuringCall.get().getPrincipal()).userId()).isEqualTo(alice);
        assertThat(seenAfterwards.get(5, TimeUnit.SECONDS)).isNull();
    }

    private McpServerFeatures.SyncToolSpecification syncTool(String name) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        McpToolErrors errors = new McpToolErrors(beans.getBeanProvider(MeterRegistry.class));
        McpToolConfig.DevflowMcpTools tools = new McpToolConfig.DevflowMcpTools(aiService, new AiActorProvider(),
                errors);
        ToolCallback callback = List.of(MethodToolCallbackProvider.builder().toolObjects(tools).build()
                        .getToolCallbacks()).stream()
                .filter(candidate -> candidate.getToolDefinition().name().equals(name))
                .findFirst().orElseThrow();
        return McpToolUtils.toSyncToolSpecification(callback);
    }

    private static void authenticate(UUID userId) {
        AuthenticatedActor actor = () -> userId;
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of()));
    }
}
