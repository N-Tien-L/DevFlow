package io.devflow.split;

import java.util.function.BooleanSupplier;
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
import org.springframework.context.annotation.Bean;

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
        var app = new SpringApplication(Management.class);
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
    HealthIndicator ownerHealthIndicator(BooleanSupplier ready) {
        return () -> ready.getAsBoolean() ? Health.up().build() : Health.down().build();
    }

    @Bean(destroyMethod = "close")
    AutoCloseable resourceCleanup(Runnable onShutdown) {
        return onShutdown::run;
    }
}
