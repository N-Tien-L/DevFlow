package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.EnumSet;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.apache.catalina.valves.RemoteIpValve;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityProbesAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.MetricsEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.servlet.ServletManagementContextAutoConfiguration;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.availability.ApplicationAvailabilityAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/** Shared HTTP and health infrastructure. Owners opt in to their domain components. */
@SpringBootConfiguration
@ComponentScan("io.devflow.split.ws")
@ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class,
        DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
        WebSocketServletAutoConfiguration.class,
        JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
        EndpointAutoConfiguration.class, WebEndpointAutoConfiguration.class,
        ApplicationAvailabilityAutoConfiguration.class, AvailabilityProbesAutoConfiguration.class,
        HealthContributorAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
        MetricsEndpointAutoConfiguration.class, ManagementContextAutoConfiguration.class, ServletManagementContextAutoConfiguration.class})
public class Management {
    private static final String OWNER_PROPERTY = "devflow.split.owner";
    /** An owner that registers a singleton with this name serves its own public routes. */
    static final String OWNER_REST_ROUTES = "ownerRestRoutes";

    static void start(BooleanSupplier ready, Runnable close) {
        start("", ready, close);
    }

    static void start(String owner, BooleanSupplier ready, Runnable close) {
        start(owner, ready, close, beans -> {});
    }

    static void start(String owner, BooleanSupplier ready, Runnable close, Consumer<SingletonBeanRegistry> configure) {
        var app = new SpringApplication(Management.class);
        String resolvedOwner = owner == null ? "" : owner.trim();
        app.setDefaultProperties(defaults(resolvedOwner));
        app.addInitializers(ctx -> {
            ctx.getBeanFactory().registerSingleton("ready", ready);
            ctx.getBeanFactory().registerSingleton("onShutdown", close);
            var registry = ctx.getBeanFactory();
            registry.registerSingleton("splitMeters", new SimpleMeterRegistry());
            configure.accept(registry);
            var resources = java.util.List.of("signedWebhook", "gitJobs", "gitRelay", "gitEvents",
                    "inboxEvents", "boardRelayShutdown", "boardReads", "actorReads", "gitCiExcerptReads",
                    "aiCiEvents", "aiSummaryJobs", "aiSummaryRelay", "splitMeters");
            // registerSingleton does not infer destruction callbacks for prebuilt resources.
            ctx.addApplicationListener(event -> {
                if (event instanceof org.springframework.context.event.ContextClosedEvent closed
                        && closed.getApplicationContext() == ctx) {
                    for (String name : resources) {
                        if (registry.getSingleton(name) instanceof AutoCloseable resource) {
                            try {
                                resource.close();
                            } catch (Exception failure) {
                                org.slf4j.LoggerFactory.getLogger(Management.class).warn("Failed to close {}", name);
                            }
                        }
                    }
                }
            });
        });
        app.run("--server.port=8080", "--management.server.port=8081",
                "--server.shutdown=graceful", "--spring.lifecycle.timeout-per-shutdown-phase=15s",
                "--spring.threads.virtual.enabled=true", "--spring.main.banner-mode=off",
                "--management.endpoints.web.exposure.include=health,metrics",
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,owner");
    }

    static Map<String, Object> defaults(String owner) {
        return Map.of(
                "spring.task.scheduling.enabled", "false",
                OWNER_PROPERTY, owner);
    }

    static MeterRegistry meters(SingletonBeanRegistry beans) {
        return (MeterRegistry) beans.getSingleton("splitMeters");
    }

    @Bean
    RestrictedRoutePolicy restrictedRoutePolicy() {
        return ServiceLoader.load(RestrictedRoutePolicy.class)
                .findFirst()
                .orElseGet(DefaultRestrictedRoutePolicy::new);
    }

    @Bean
    FilterRegistrationBean<RestrictedRouteEnforcementFilter> restrictedRouteEnforcementFilter(
            RestrictedRoutePolicy policy,
            Environment env,
            SplitRuntimeEndpoints endpoints,
            ObjectProvider<SplitRuntimeEndpoints.GatewayRealtime> realtime) {
        int managementPort = env.getProperty("management.server.port", Integer.class, 8081);
        String ownerWireName = env.getProperty(OWNER_PROPERTY, "");
        boolean directOwnerCall = ownerWireName != null && !ownerWireName.isBlank();
        ServiceOwner targetOwner = directOwnerCall ? ServiceOwner.fromWireName(ownerWireName) : null;
        var gatewayRealtime = realtime.getIfAvailable();
        var registration = new FilterRegistrationBean<>(
                new RestrictedRouteEnforcementFilter(policy, directOwnerCall, targetOwner, managementPort,
                        endpoints, gatewayRealtime == null ? null : gatewayRealtime::acceptsOrigin));
        registration.setName("restrictedRouteEnforcementFilter");
        registration.addUrlPatterns("/*");
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    /** Buffers bodies on an owner before its own filters, so the gateway signature can cover them. */
    @Bean
    FilterRegistrationBean<OncePerRequestFilter> signedBody(Environment env, ObjectMapper mapper) {
        var registration = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                    FilterChain chain) throws ServletException, IOException {
                try (var body = RequestSignature.readBody(request)) {
                    if (body.status() == 200) {
                        chain.doFilter(RequestSignature.withBody(request, body.bytes()), response);
                        return;
                    }
                    response.setStatus(body.status());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    mapper.writeValue(response.getOutputStream(), Map.of("type", "about:blank",
                            "title", HttpStatus.valueOf(body.status()).getReasonPhrase(), "status", body.status(),
                            "code", body.code()));
                }
            }
        });
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1); // After the route policy.
        registration.setEnabled(!env.getProperty(OWNER_PROPERTY, "").isBlank());
        return registration;
    }

    /**
     * The gateway reads X-Forwarded-For only from the peers named here, a pattern of full addresses. Without the
     * setting it uses the connection's own address. Owners take the client address from the signed gateway header.
     */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> gatewayClientAddress(Environment env) {
        return factory -> {
            String trusted = env.getProperty("devflow.split.trusted-proxies", "");
            if (env.getProperty(OWNER_PROPERTY, "").isBlank() && !trusted.isBlank()) {
                var forwarded = new RemoteIpValve();
                forwarded.setInternalProxies(trusted);
                forwarded.setRemoteIpHeader("X-Forwarded-For");
                factory.addEngineValves(forwarded);
            }
        };
    }

    @Bean
    HealthIndicator ownerHealthIndicator(BooleanSupplier ready) {
        return () -> ready.getAsBoolean() ? Health.up().build() : Health.down().build();
    }

    @Bean
    SplitRuntimeEndpoints splitRuntimeEndpoints(Environment env,
            ObjectProvider<InternalAuthDecisionService> auth,
            ObjectProvider<MembershipReads> memberships,
            ObjectProvider<SplitRuntimeEndpoints.BoardReader> board,
            ObjectProvider<SplitRuntimeEndpoints.BoardWriter> boardWriter,
            ObjectProvider<SplitRuntimeEndpoints.GatewayRealtime> realtime) {
        return new SplitRuntimeEndpoints(env.getProperty(OWNER_PROPERTY, ""),
                auth.getIfAvailable(), memberships.getIfAvailable(), board.getIfAvailable(), boardWriter.getIfAvailable(),
                realtime.getIfAvailable(),
                env.getProperty("devflow.split.auth-url", "http://auth:8080"),
                env.getProperty("devflow.split.board-url", "http://board:8080"),
                env.getProperty("devflow.split.notification-url", "http://notification:8080"),
                env.getProperty("devflow.split.gitci-url", "http://gitci:8080"),
                SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                        System.getenv("SPLIT_INTERNAL_SECRET_FILE"))));
    }

    @Bean
    @ConditionalOnProperty(name = OWNER_PROPERTY, havingValue = "auth")
    OwnerRoutes.AuthDecisions authDecisionRoutes(SplitRuntimeEndpoints endpoints) {
        return new OwnerRoutes.AuthDecisions(endpoints);
    }

    @Bean
    @ConditionalOnProperty(name = OWNER_PROPERTY, havingValue = "auth")
    @ConditionalOnMissingBean(name = OWNER_REST_ROUTES)
    OwnerRoutes.InterimAuth interimAuthRoutes(SplitRuntimeEndpoints endpoints) {
        return new OwnerRoutes.InterimAuth(endpoints);
    }

    @Bean
    @ConditionalOnProperty(name = OWNER_PROPERTY, havingValue = "board")
    @ConditionalOnMissingBean(name = OWNER_REST_ROUTES)
    OwnerRoutes.InterimBoard interimBoardRoutes(SplitRuntimeEndpoints endpoints) {
        return new OwnerRoutes.InterimBoard(endpoints);
    }

    @Bean(destroyMethod = "close")
    AutoCloseable resourceCleanup(Runnable onShutdown) {
        return onShutdown::run;
    }
}
