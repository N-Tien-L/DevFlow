package io.devflow.split;

import io.devflow.split.contract.auth.InternalAuthDecisionService;
import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.DispatcherType;
import java.util.EnumSet;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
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
import org.springframework.boot.autoconfigure.availability.ApplicationAvailabilityAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.websocket.servlet.WebSocketServletAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;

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
    static void start(BooleanSupplier ready, Runnable close) {
        start("", ready, close);
    }

    static void start(String owner, BooleanSupplier ready, Runnable close) {
        start(owner, ready, close, beans -> {});
    }

    static void start(String owner, BooleanSupplier ready, Runnable close, Consumer<SingletonBeanRegistry> configure) {
        var app = new SpringApplication(Management.class);
        String resolvedOwner = owner == null ? "" : owner.trim();
        app.setDefaultProperties(Map.of(
                "spring.task.scheduling.enabled", "false",
                "devflow.split.owner", resolvedOwner));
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
        String ownerWireName = env.getProperty("devflow.split.owner", "");
        boolean directOwnerCall = ownerWireName != null && !ownerWireName.isBlank();
        ServiceOwner targetOwner = directOwnerCall ? ServiceOwner.fromWireName(ownerWireName) : null;
        var gatewayRealtime = realtime.getIfAvailable();
        var registration = new FilterRegistrationBean<>(
                new RestrictedRouteEnforcementFilter(policy, directOwnerCall, targetOwner, managementPort,
                        endpoints::forwardToOwner, gatewayRealtime == null ? null : gatewayRealtime::acceptsOrigin));
        registration.setName("restrictedRouteEnforcementFilter");
        registration.addUrlPatterns("/*");
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    HealthIndicator ownerHealthIndicator(BooleanSupplier ready) {
        return () -> ready.getAsBoolean() ? Health.up().build() : Health.down().build();
    }

    @Bean
    SplitRuntimeEndpoints splitRuntimeEndpoints(Environment env,
            ObjectProvider<InternalAuthDecisionService> auth,
            ObjectProvider<SplitRuntimeEndpoints.BoardReader> board,
            ObjectProvider<SplitRuntimeEndpoints.BoardWriter> boardWriter,
            ObjectProvider<SplitRuntimeEndpoints.GatewayRealtime> realtime) {
        return new SplitRuntimeEndpoints(env.getProperty("devflow.split.owner", ""),
                auth.getIfAvailable(), board.getIfAvailable(), boardWriter.getIfAvailable(),
                realtime.getIfAvailable(),
                env.getProperty("devflow.split.auth-url", "http://auth:8080"),
                env.getProperty("devflow.split.board-url", "http://board:8080"),
                env.getProperty("devflow.split.notification-url", "http://notification:8080"),
                SplitRuntimeEndpoints.loadInternalHmacKey(env.getProperty("devflow.split.internal-secret-file",
                        System.getenv("SPLIT_INTERNAL_SECRET_FILE"))));
    }

    @Bean(destroyMethod = "close")
    AutoCloseable resourceCleanup(Runnable onShutdown) {
        return onShutdown::run;
    }
}
