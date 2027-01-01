package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.AiRestConfiguration;
import io.devflow.ai.internal.ChatStreamService;
import io.devflow.ai.internal.analysis.CiAnalysisController;
import io.devflow.ai.internal.analysis.CiAnalysisFence;
import io.devflow.ai.internal.analysis.CiAnalysisPoller;
import io.devflow.ai.internal.analysis.CiAnalysisStore;
import io.devflow.ai.internal.analysis.CiAnalysisWorker;
import io.devflow.ai.internal.ask.DeadlineRiskController;
import io.devflow.ai.internal.ask.ProjectAskController;
import io.devflow.ai.internal.assistant.AssistantController;
import io.devflow.ai.internal.fix.SuggestedFixGenerator;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.breakdown.TaskBreakdownController;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.draft.BoardDraftController;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiCallBudget;
import io.devflow.ai.internal.llm.AiProviderInfo;
import io.devflow.ai.internal.outcome.AnswerOutcomes;
import io.devflow.ai.internal.plan.PlanController;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.taskhelp.TaskHelpController;
import io.devflow.ai.internal.taskhelp.TaskSummaryStore;
import io.devflow.common.security.AuthenticatedActor;
import io.devflow.split.ai.AiTaskSummaries;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import io.devflow.split.transport.ErasedWorkspaces;
import io.devflow.split.transport.RemovedTasks;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.aopalliance.intercept.MethodInterceptor;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.internal.ci.StoredCiSummaries;
import io.devflow.ai.internal.fix.AiChecklistController;
import io.devflow.ai.internal.fix.SuggestedFixController;
import io.devflow.ai.internal.qa.ProjectQueryController;
import io.devflow.ai.internal.summary.TaskSummaryController;
import java.time.OffsetDateTime;
import javax.sql.DataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.filter.OncePerRequestFilter;

@Import({AiRestConfiguration.class, AiMcpConfiguration.class})
class AiOwnerConfiguration {
    private static final Set<Class<?>> CONTROLLERS = Set.of(BoardDraftController.class, TaskBreakdownController.class,
            ProjectQueryController.class, TaskSummaryController.class, SuggestedFixController.class,
            AiChecklistController.class, CiAnalysisController.class, AssistantController.class,
            ProjectAskController.class, TaskHelpController.class, PlanController.class,
            DeadlineRiskController.class);
    /** The gateway's own limit for an AI write; its deadline can only shorten this. */
    private static final Duration LONGEST_ANSWER = Duration.ofSeconds(60);
    /** Time kept after the last provider call for the session and membership checks. */
    private static final Duration RECHECK = Duration.ofMillis(2L * SplitAuthHeaders.INTERNAL_BUDGET_MS);

    @Bean
    AiOwnerReads aiOwnerReads(SplitRuntimeEndpoints endpoints, Environment env) {
        return new AiOwnerReads(endpoints, privateReads(env));
    }

    /** Null without the key that all private reads need. */
    static ScopedReads privateReads(Environment env) {
        byte[] key = SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                System.getenv("SPLIT_INTERNAL_SECRET_FILE")));
        return key == null ? null : new ScopedReads("ai", key, owner ->
                env.getProperty("devflow.split." + owner + "-reads-url", "http://" + owner + ":8083"));
    }

    @Bean
    AiOwnerGitReads aiOwnerGitReads(AiOwnerReads reads) {
        return new AiOwnerGitReads(reads);
    }

    @Bean(destroyMethod = "close")
    RealtimeRelay aiChatRelay(Environment env, MeterRegistry meters) {
        return new RealtimeRelay("ai", URI.create(env.getProperty("devflow.split.relay-url", "http://gateway:8083/relay")),
                SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                        System.getenv("SPLIT_INTERNAL_SECRET_FILE"))), meters);
    }

    @Bean
    AiChatEndpoint aiChatEndpoint(ChatStreamService chat, AiOwnerReads reads, SplitRuntimeEndpoints endpoints,
            RealtimeRelay relay, AiProperties settings, AiProviderInfo provider) {
        return new AiChatEndpoint(chat, reads, endpoints, relay,
                () -> providerCalls(settings, Instant.now().plus(LONGEST_ANSWER)), provider.isDeterministic());
    }

    private static AiCallBudget providerCalls(AiProperties settings, Instant deadline) {
        var provider = settings.endpoint(settings.getProvider());
        return AiCallBudget.open(settings.getResilience().getMaxAttempts(), deadline,
                provider == null ? Duration.ZERO : provider.getReadTimeout());
    }

    /** The task routes read one row of AI's own database, so no JPA context is needed for them. */
    @Bean
    StoredCiSummaries storedCiSummaries(ObjectProvider<DataSource> data) {
        return storedCiSummaries(data, "pipeline_id=?");
    }

    /** The first row of the caller's workspace that matches, newest attempt first. */
    static StoredCiSummaries storedCiSummaries(ObjectProvider<DataSource> data, String condition) {
        return (workspaceId, id) -> {
            try {
                var jdbc = new JdbcTemplate(data.getObject());
                jdbc.setQueryTimeout(2);
                return jdbc.query("""
                        SELECT pipeline_id, workspace_id, provider_run_id, run_attempt, repo, commit_sha,
                               summary_markdown, created_at
                        FROM ai_ci_summaries WHERE workspace_id=?
                        """ + " AND " + condition + " ORDER BY run_attempt DESC, created_at DESC LIMIT 1",
                        (row, index) -> new CiFailureSummary(row.getString("pipeline_id"),
                        row.getObject("workspace_id", UUID.class), row.getString("provider_run_id"),
                        row.getObject("run_attempt", Integer.class), row.getString("repo"), row.getString("commit_sha"),
                        row.getString("summary_markdown"),
                        row.getObject("created_at", OffsetDateTime.class).toInstant()), workspaceId, id)
                        .stream().findFirst();
            } catch (DataAccessException unavailable) {
                LoggerFactory.getLogger(AiOwnerConfiguration.class).error(
                        "Stored CI summary read failed workspaceId={} exceptionType={}", workspaceId,
                        unavailable.getClass().getSimpleName());
                throw AiApiException.serviceUnavailable("CI_DATA_UNAVAILABLE",
                        "The CI failure data for this task could not be loaded. Please try again later.");
            }
        };
    }

    /** The record of AI answers. The property decides; the database is needed only while it is on, and for the purge. */
    @Bean
    AnswerOutcomes answerOutcomes(ObjectProvider<DataSource> data, WorkspaceMembershipChecker membership,
            Environment env, MeterRegistry meters) {
        boolean enabled = env.getProperty("devflow.ai.outcomes.enabled", Boolean.class, false);
        DataSource source = enabled ? data.getObject() : data.getIfAvailable();
        return new AnswerOutcomes(source, source == null ? null : new DataSourceTransactionManager(source),
                workspace -> requireNotErased(source, workspace), membership, enabled, meters, Clock.systemUTC());
    }

    /** Waits for a running erasure, so that an answer that is just ready leaves no row of a deleted workspace. */
    private static void requireNotErased(DataSource data, UUID workspace) {
        boolean erased = Boolean.TRUE.equals(new JdbcTemplate(data).execute((ConnectionCallback<Boolean>) conn -> {
            try (var limit = conn.createStatement()) {
                limit.execute("SET LOCAL statement_timeout = '1s'");
            }
            RemovedTasks.lock(conn, workspace, List.of());
            return ErasedWorkspaces.contains(conn, workspace);
        }));
        if (erased) throw new IllegalStateException("Workspace erased");
    }

    @Bean
    CiAnalysisStore ciAnalysisStore(ObjectProvider<DataSource> data) {
        return new CiAnalysisStore(data::getIfAvailable,
                () -> new TransactionTemplate(new DataSourceTransactionManager(data.getObject())));
    }

    @Bean
    TaskSummaryStore taskSummaryStore(ObjectProvider<DataSource> data) {
        return AiTaskSummaries.store(data::getIfAvailable);
    }

    /** The marker of an erased workspace, checked while the fence of erasure is held. */
    @Bean
    CiAnalysisFence ciAnalysisFence(ObjectProvider<DataSource> data) {
        return workspace -> Boolean.TRUE.equals(new JdbcTemplate(data.getObject())
                .execute((ConnectionCallback<Boolean>) conn -> {
                    RemovedTasks.lock(conn, workspace, List.of());
                    return !ErasedWorkspaces.contains(conn, workspace);
                }));
    }

    /** Works through the stored analyses on its own thread. Null parts leave it off, as in tests without a database. */
    @Bean(destroyMethod = "close")
    AutoCloseable ciAnalysisWorker(ObjectProvider<DataSource> data, Environment env, CiAnalysisStore store,
            CiAnalysisFence fence, AiChatGateway gateway, AiProperties properties, ObjectProvider<MeterRegistry> meters,
            ObjectProvider<AiSummaryWorker> summaries) {
        DataSource source = data.getIfAvailable();
        ScopedReads reads = privateReads(env);
        if (source == null || reads == null || !properties.getAutoAnalysis().isWorker()) return () -> {};
        var poller = new CiAnalysisPoller(store, new AiAnalysisSources(reads,
                (workspace, pipeline) -> summaries.ifAvailable(worker -> worker.refresh(workspace, pipeline))),
                new SuggestedFixGenerator(gateway, properties), new AiAnalysisOutbox(source), fence, properties,
                meters.getIfAvailable(SimpleMeterRegistry::new), Clock.systemUTC());
        return new CiAnalysisWorker(poller, properties.getAutoAnalysis().getPollInterval());
    }

    /** The provider key comes from a secret file and from nowhere else. */
    @Bean
    static BeanPostProcessor aiProviderKey(Environment env) {
        Path file = Path.of(env.getProperty("devflow.split.ai-provider-key-file", "/run/secrets/ai_provider_key"));
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof AiProperties properties) {
                    var endpoint = properties.endpoint(properties.getProvider());
                    if (endpoint != null) endpoint.setApiKey(providerKey(file));
                }
                return bean;
            }
        };
    }

    /** Empty when there is no usable key. Nothing here may put the content into a message. */
    private static String providerKey(Path file) {
        var log = LoggerFactory.getLogger(AiOwnerConfiguration.class);
        try {
            String key = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).strip();
            // A header value with spaces or line breaks would be echoed by the HTTP client's own error.
            if (key.chars().allMatch(c -> c > ' ' && c < 127)) return key;
            log.warn("The AI provider key file does not hold a single key; no provider is used");
        } catch (NoSuchFileException absent) {
            return "";
        } catch (IOException unreadable) {
            log.warn("The AI provider key file cannot be read; no provider is used");
        }
        return "";
    }

    @Bean
    static DefaultAdvisorAutoProxyCreator aiProxies() {
        var proxies = new DefaultAdvisorAutoProxyCreator();
        proxies.setProxyTargetClass(true);
        return proxies;
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static StaticMethodMatcherPointcutAdvisor aiAccess(ObjectProvider<AiOwnerReads> reads,
            ObjectProvider<SplitRuntimeEndpoints> endpoints, ObjectProvider<AiProperties> properties,
            ObjectProvider<AnswerOutcomes> outcomes) {
        MethodInterceptor bounded = invocation -> {
            var gateway = endpoints.getObject().verifyGateway(AiOwnerReads.request(),
                    Instant.now().plus(LONGEST_ANSWER));
            if (gateway.status() != 200 || TransactionSynchronizationManager.isActualTransactionActive()) {
                throw AiApiException.membershipCheckUnavailable();
            }
            try (var budget = providerCalls(properties.getObject(), gateway.expiresAt().minus(RECHECK)
                    .minus(outcomes.getObject().longestDelay()))) {
                Object answer;
                try {
                    answer = invocation.proceed();
                } catch (AiApiException refused) {
                    // This refusal carries the model's own words, so it is an answer as well.
                    if ("AI_DESCRIPTION_UNPLANNABLE".equals(refused.code())) reads.getObject().release();
                    throw refused;
                }
                reads.getObject().release();
                return answer;
            }
        };
        return new StaticMethodMatcherPointcutAdvisor(bounded) {
            @Override
            public boolean matches(Method method, Class<?> targetClass) {
                return CONTROLLERS.contains(targetClass) && method.getDeclaringClass().equals(targetClass);
            }
        };
    }

    @Bean
    FilterRegistrationBean<OncePerRequestFilter> aiAuthentication(SplitRuntimeEndpoints endpoints,
            ObjectMapper mapper) {
        var authentication = new OncePerRequestFilter() {
            @Override
            protected boolean shouldNotFilter(HttpServletRequest request) {
                return "/api/v1/ai/health".equals(request.getRequestURI());
            }

            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                var decision = endpoints.verifySession(request,
                        Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
                response.setHeader("Cache-Control", "no-store");
                if (decision.status() != 200) {
                    response.setStatus(decision.status());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    mapper.writeValue(response.getOutputStream(), Map.of(
                            "type", "about:blank", "status", decision.status(), "code", decision.code()));
                    return;
                }
                var context = SecurityContextHolder.createEmptyContext();
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                        (AuthenticatedActor) decision::actorUserId, null, List.of()));
                request.setAttribute(AiOwnerReads.SESSION, decision);
                SecurityContextHolder.setContext(context);
                String correlation = correlationId(request);
                if (correlation != null) MDC.put("correlationId", correlation);
                try {
                    chain.doFilter(request, response);
                } finally {
                    MDC.remove("correlationId");
                    MDC.remove("userId");
                    SecurityContextHolder.clearContext();
                }
            }
        };
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(authentication);
        registration.addUrlPatterns("/api/v1/ai/*", "/internal/ai/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 2);
        return registration;
    }

    /** Only a well-formed ID reaches the logs. */
    static String correlationId(HttpServletRequest request) {
        try {
            String value = request.getHeader(SplitAuthHeaders.HEADER_CORRELATION_ID);
            return value == null ? null : UUID.fromString(value).toString();
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }
}
