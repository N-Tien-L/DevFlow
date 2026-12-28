package io.devflow.split;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import io.devflow.split.route.RequestTimings;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import io.micrometer.core.instrument.binder.jvm.ClassLoaderMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmGcMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmMemoryMetrics;
import io.micrometer.core.instrument.binder.jvm.JvmThreadMetrics;
import io.micrometer.core.instrument.binder.system.ProcessorMetrics;
import io.micrometer.core.instrument.binder.system.UptimeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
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
import org.springframework.boot.actuate.metrics.export.prometheus.PrometheusScrapeEndpoint;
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
<<<<<<< HEAD
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
=======
>>>>>>> docs/T-085-parity-evidence
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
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

    static void start(BooleanSupplier ready, Runnable close) {
        start("", ready, close);
    }

    static void start(String owner, BooleanSupplier ready, Runnable close) {
        start(owner, ready, close, beans -> {});
    }

    static void start(String owner, BooleanSupplier ready, Runnable close, Consumer<SingletonBeanRegistry> configure) {
        application(owner, ready, close, configure).run(arguments(8080, 8081));
    }

    static SpringApplication application(String owner, BooleanSupplier ready, Runnable close,
            Consumer<SingletonBeanRegistry> configure) {
        var app = new SpringApplication(Management.class);
        String resolvedOwner = owner == null ? "" : owner.trim();
        app.setDefaultProperties(defaults(resolvedOwner));
        app.addInitializers(ctx -> {
            ctx.getBeanFactory().registerSingleton("ready", ready);
            ctx.getBeanFactory().registerSingleton("onShutdown", close);
            var registry = ctx.getBeanFactory();
            var meters = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
            registry.registerSingleton("splitMeters", meters);
            var collections = new JvmGcMetrics();
            registry.registerSingleton("jvmCollections", collections);
            for (MeterBinder binder : java.util.List.of(collections, new JvmMemoryMetrics(), new JvmThreadMetrics(),
                    new ClassLoaderMetrics(), new ProcessorMetrics(), new UptimeMetrics())) {
                binder.bindTo(meters);
            }
            configure.accept(registry);
            var resources = java.util.List.of("signedWebhook", "gitJobs", "gitRelay", "gitEvents",
                    "inboxEvents", "boardRelayShutdown", "boardReads", "actorReads", "gitCiExcerptReads",
                    "aiCiEvents", "aiSummaryJobs", "aiSummaryRelay", "realtimeRelay", "jvmCollections", "splitMeters");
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
        return app;
    }

    static String[] arguments(int port, int managementPort) {
        return new String[] {"--server.port=" + port, "--management.server.port=" + managementPort,
                "--server.shutdown=graceful", "--spring.lifecycle.timeout-per-shutdown-phase=15s",
                "--spring.threads.virtual.enabled=true", "--spring.main.banner-mode=off",
                "--management.endpoints.web.exposure.include=health,metrics,prometheus",
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,owner"};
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
            ObjectProvider<SplitRuntimeEndpoints.GatewayRealtime> realtime,
<<<<<<< HEAD
            ObjectProvider<GatewayMcp> mcp,
            ObjectProvider<MeterRegistry> meters) {
=======
            ObjectProvider<GatewayMcp> mcp) {
>>>>>>> docs/T-085-parity-evidence
        int managementPort = env.getProperty("management.server.port", Integer.class, 8081);
        String ownerWireName = env.getProperty(OWNER_PROPERTY, "");
        boolean directOwnerCall = ownerWireName != null && !ownerWireName.isBlank();
        ServiceOwner targetOwner = directOwnerCall ? ServiceOwner.fromWireName(ownerWireName) : null;
        var gatewayRealtime = realtime.getIfAvailable();
<<<<<<< HEAD
        var filter = new RestrictedRouteEnforcementFilter(policy, directOwnerCall, targetOwner, managementPort,
                endpoints, gatewayRealtime == null ? null : gatewayRealtime::acceptsOrigin, mcp.getIfAvailable());
        meters.ifAvailable(registry -> filter.timedBy(new RequestTimings(registry)));
        var registration = new FilterRegistrationBean<>(filter);
=======
        var registration = new FilterRegistrationBean<>(
                new RestrictedRouteEnforcementFilter(policy, directOwnerCall, targetOwner, managementPort,
                        endpoints, gatewayRealtime == null ? null : gatewayRealtime::acceptsOrigin,
                        mcp.getIfAvailable()));
>>>>>>> docs/T-085-parity-evidence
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

    /** Only with the registry that {@link #application} creates. */
    @Bean
    @ConditionalOnBean(PrometheusMeterRegistry.class)
    PrometheusScrapeEndpoint prometheusScrapeEndpoint(PrometheusMeterRegistry meters) {
        return new PrometheusScrapeEndpoint(meters.getPrometheusRegistry(), new java.util.Properties());
    }

    @Bean
    HealthIndicator ownerHealthIndicator(BooleanSupplier ready) {
        return () -> ready.getAsBoolean() ? Health.up().build() : Health.down().build();
    }

    @Bean
    SplitRuntimeEndpoints splitRuntimeEndpoints(Environment env,
            ObjectProvider<InternalAuthDecisionService> auth,
            ObjectProvider<MembershipReads> memberships,
            ObjectProvider<SplitRuntimeEndpoints.GatewayRealtime> realtime) {
        return new SplitRuntimeEndpoints(env.getProperty(OWNER_PROPERTY, ""),
                auth.getIfAvailable(), memberships.getIfAvailable(), realtime.getIfAvailable(),
                env.getProperty("devflow.split.auth-url", "http://auth:8080"),
                env.getProperty("devflow.split.board-url", "http://board:8080"),
                env.getProperty("devflow.split.notification-url", "http://notification:8080"),
                env.getProperty("devflow.split.gitci-url", "http://gitci:8080"),
                env.getProperty("devflow.split.ai-url", "http://ai:8080"),
                SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                        System.getenv("SPLIT_INTERNAL_SECRET_FILE"))));
    }

    @Bean
    @ConditionalOnProperty(name = OWNER_PROPERTY, havingValue = "auth")
    OwnerRoutes.AuthDecisions authDecisionRoutes(SplitRuntimeEndpoints endpoints) {
        return new OwnerRoutes.AuthDecisions(endpoints);
    }

    @Bean
    @ConditionalOnExpression("'${devflow.split.owner:}'.isBlank()")
    GatewayMcp gatewayMcp(Environment env, ObjectMapper mapper, ObjectProvider<MeterRegistry> meters) {
        return new GatewayMcp(env, mapper, meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    @Bean(destroyMethod = "close")
    AutoCloseable resourceCleanup(Runnable onShutdown) {
        return onShutdown::run;
    }
}
