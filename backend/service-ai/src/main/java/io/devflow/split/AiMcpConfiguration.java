package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.AiMcpServerConfiguration;
import io.devflow.ai.internal.AiService;
import io.devflow.ai.internal.McpToolConfig.DevflowMcpTools;
import io.devflow.ai.internal.ask.ProjectAskService;
import io.devflow.ai.internal.ask.RiskLabels;
import io.devflow.ai.internal.ci.CiSummaryLookupService;
import io.devflow.ai.internal.ci.StoredCiSummaries;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.mcp.McpSessionRegistry;
import io.devflow.ai.internal.qa.ProjectQueryService;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.tasks.MyTasksService;
import io.devflow.ai.internal.tasks.TaskDetailsService;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.split.contract.route.McpRoutes;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** The MCP server of AI. It never sees an access token, only who the gateway says is calling. */
@Import(AiMcpServerConfiguration.class)
class AiMcpConfiguration {
    /** The gateway's own limit for a message; its deadline can only shorten this. */
    private static final Duration LONGEST_MESSAGE = Duration.ofSeconds(60);

    /**
     * The monolith's tools over reads that know the caller by token ID. The parts are built here and are no beans, so
     * the REST routes keep theirs, which need a session.
     */
    @Bean
    DevflowMcpTools mcpTools(Environment env, ObjectProvider<DataSource> data, StoredCiSummaries attempts,
            AiChatGateway gateway, AiRateLimiter limiter, AiProperties properties, AiMetrics metrics,
            LogSanitizer sanitizer, RiskLabels riskLabels, AiActorProvider actors, ObjectProvider<Clock> clock,
            ObjectProvider<MeterRegistry> meters) {
        var reads = new AiMcpReads(AiOwnerConfiguration.privateReads(env));
        var membership = new WorkspaceMembershipChecker(reads::decide);
        var git = new AiOwnerGitReads(reads);
        var tools = new AiService(null, null,
                new ProjectQueryService(gateway, limiter, membership, reads, reads, properties, metrics, sanitizer, clock),
                new CiSummaryLookupService(attempts, AiOwnerConfiguration.storedCiSummaries(data, "provider_run_id=?"),
                        membership),
                new MyTasksService(membership, reads, reads, properties),
                new TaskCiSummaryResolver(git, attempts, membership), null, null, null, null,
                ProjectAskService.rulesOnly(reads, git, reads, membership, riskLabels, properties, meters),
                new TaskDetailsService(membership, reads, git, reads, properties, sanitizer));
        return new DevflowMcpTools(tools, actors, new AiMcpCalls(meters, reads, properties));
    }

    @Bean(destroyMethod = "close")
    AiMcpStreams mcpStreams(McpSessionRegistry sessions, Environment env) {
        return new AiMcpStreams(sessions,
                env.getProperty("devflow.ai.mcp.max-sessions", Integer.class, 320),
                env.getProperty("devflow.split.mcp.heartbeat", Duration.class, Duration.ofSeconds(10)),
                env.getProperty("devflow.split.mcp.lifetime", Duration.class, Duration.ofHours(12)));
    }

    /** Between the sign-in and the filter that binds the session, so that every byte of a stream passes here last. */
    @Bean
    FilterRegistrationBean<AiMcpStreams> mcpStreamFilter(AiMcpStreams streams) {
        var registration = new FilterRegistrationBean<>(streams);
        registration.addUrlPatterns(McpRoutes.STREAM);
        registration.setOrder(SecurityProperties.DEFAULT_FILTER_ORDER + 5);
        return registration;
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> mcpAuthentication(SplitRuntimeEndpoints endpoints,
            AiMcpStreams streams, ObjectMapper mapper) {
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                var gateway = endpoints.verifyGateway(request, Instant.now().plus(LONGEST_MESSAGE));
                var caller = gateway.status() == 200 ? caller(request, gateway.expiresAt()) : null;
                if (caller == null) {
                    int status = gateway.status() == 200 ? 403 : gateway.status();
                    response.setStatus(status);
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    mapper.writeValue(response.getOutputStream(), Map.of("type", "about:blank", "status", status,
                            "code", gateway.status() == 200 ? "FORGED_INTERNAL_CALLER" : gateway.code()));
                    return;
                }
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(caller, null, List.of()));
                SecurityContextHolder.setContext(context);
                String correlation = AiOwnerConfiguration.correlationId(request);
                if (correlation != null) MDC.put("correlationId", correlation);
                try {
                    if (McpRoutes.MESSAGE.equals(request.getRequestURI())) {
                        // The SDK waits for the tool without a limit of its own.
                        streams.interruptAt(caller.deadline(), () -> chain.doFilter(request, response));
                    } else {
                        chain.doFilter(request, response);
                    }
                } finally {
                    MDC.remove("correlationId");
                    MDC.remove("userId");
                    SecurityContextHolder.clearContext();
                }
            }
        });
        registration.addUrlPatterns(McpRoutes.STREAM, McpRoutes.MESSAGE);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    /** Null unless the signed identity is complete and has the scope. A request with a token of its own is refused. */
    private static McpToolCaller caller(HttpServletRequest request, Instant deadline) {
        UUID user = RealtimeTarget.exactUuid(RequestSignature.single(request, RequestSignature.ACTOR));
        UUID token = RealtimeTarget.exactUuid(RequestSignature.single(request, RequestSignature.TOKEN_ID));
        String scopes = RequestSignature.single(request, RequestSignature.SCOPES);
        if (user == null || token == null || !McpToolCaller.SCOPE.equals(scopes)
                || request.getHeader(HttpHeaders.AUTHORIZATION) != null) {
            return null;
        }
        return new McpToolCaller(user, token, Set.of(scopes), deadline);
    }
}
