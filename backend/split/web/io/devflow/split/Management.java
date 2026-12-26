package io.devflow.split;

import io.devflow.split.contract.route.RestrictedRoutePolicy;
import io.devflow.split.contract.route.ServiceOwner;
import io.devflow.split.route.DefaultRestrictedRoutePolicy;
import io.devflow.split.route.RestrictedRouteEnforcementFilter;
import jakarta.servlet.DispatcherType;
import java.util.EnumSet;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.BooleanSupplier;
import org.springframework.core.env.Environment;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityProbesAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthEndpointAutoConfiguration;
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
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/** Import only HTTP and health infrastructure. Domain components stay closed. */
@SpringBootConfiguration
@ImportAutoConfiguration({ServletWebServerFactoryAutoConfiguration.class,
        DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
        JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
        EndpointAutoConfiguration.class, WebEndpointAutoConfiguration.class,
        ApplicationAvailabilityAutoConfiguration.class, AvailabilityProbesAutoConfiguration.class,
        HealthContributorAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
        ManagementContextAutoConfiguration.class, ServletManagementContextAutoConfiguration.class})
public class Management {
    static void start(BooleanSupplier ready, Runnable close) {
        start("", ready, close);
    }

    static void start(String owner, BooleanSupplier ready, Runnable close) {
        var app = new SpringApplication(Management.class);
        String resolvedOwner = owner == null ? "" : owner.trim();
        app.setDefaultProperties(Map.of(
                "spring.task.scheduling.enabled", "false",
                "devflow.split.owner", resolvedOwner));
        app.addInitializers(ctx -> {
            ctx.getBeanFactory().registerSingleton("ready", ready);
            ctx.getBeanFactory().registerSingleton("onShutdown", close);
        });
        app.run("--server.port=8080", "--management.server.port=8081",
                "--server.shutdown=graceful", "--spring.lifecycle.timeout-per-shutdown-phase=15s",
                "--spring.threads.virtual.enabled=true", "--spring.main.banner-mode=off",
                "--management.endpoints.web.exposure.include=health",
                "--management.endpoint.health.probes.enabled=true",
                "--management.endpoint.health.group.readiness.include=readinessState,owner");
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
            Environment env) {
        int managementPort = env.getProperty("management.server.port", Integer.class, 8081);
        String ownerWireName = env.getProperty("devflow.split.owner", "");
        boolean directOwnerCall = ownerWireName != null && !ownerWireName.isBlank();
        ServiceOwner targetOwner = directOwnerCall ? ServiceOwner.fromWireName(ownerWireName) : null;
        var registration = new FilterRegistrationBean<>(
                new RestrictedRouteEnforcementFilter(policy, directOwnerCall, targetOwner, managementPort));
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
    SplitRuntimeEndpoints splitRuntimeEndpoints(Environment env, RestrictedRoutePolicy policy) {
        return new SplitRuntimeEndpoints(env.getProperty("devflow.split.owner", ""), policy);
    }

    @Bean(destroyMethod = "close")
    AutoCloseable resourceCleanup(Runnable onShutdown) {
        return onShutdown::run;
    }
}
