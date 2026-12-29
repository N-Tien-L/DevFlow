package io.devflow.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Puts {@link DatabaseBusyExceptionResolver} first, ahead of the {@code @ExceptionHandler} resolver (T-050, D4). */
@Configuration
public class DatabaseBusyWebConfiguration implements WebMvcConfigurer {

    private final DatabaseBusyExceptionResolver resolver;

    public DatabaseBusyWebConfiguration(ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.resolver = new DatabaseBusyExceptionResolver(objectMapper, meterRegistry);
    }

    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        resolvers.add(0, resolver);
    }
}
