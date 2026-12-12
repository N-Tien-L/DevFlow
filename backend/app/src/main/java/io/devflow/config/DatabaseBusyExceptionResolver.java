package io.devflow.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.SQLTransientConnectionException;
import java.time.Instant;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * Answers 503 {@code DATABASE_BUSY} with {@code Retry-After} when a request fails because no database connection
 * was available within the pool's connection timeout (T-050, design D4).
 *
 * <p>It runs ahead of the module advices (registered at index 0 by {@link DatabaseBusyWebConfiguration}), whose
 * catch-all handlers would otherwise turn pool exhaustion into a 500. It matches only when the cause chain holds
 * {@link CannotGetJdbcConnectionException} or {@link SQLTransientConnectionException}, which covers the
 * transaction, JPA and data-access wrappers. Module exceptions that already report the outage with their own 503
 * code carry no cause, so they are left to their advices and keep their code.
 *
 * <p>Not a bean on purpose: as a bean, the dispatcher would also call it outside the resolver chain.
 */
public final class DatabaseBusyExceptionResolver implements HandlerExceptionResolver {

    static final String CODE = "DATABASE_BUSY";
    static final long RETRY_AFTER_SECONDS = 2;
    static final String METRIC = "devflow.http.database_busy";

    private static final Logger log = LoggerFactory.getLogger(DatabaseBusyExceptionResolver.class);
    private static final int MAX_CAUSE_DEPTH = 32;

    private final ObjectMapper objectMapper;
    private final Counter rejections;

    public DatabaseBusyExceptionResolver(ObjectMapper objectMapper, MeterRegistry meterRegistry) {
        this.objectMapper = objectMapper;
        // Registered up front so the counter is scraped (at 0) before the first rejection.
        this.rejections = Counter.builder(METRIC)
                .description("Requests answered 503 DATABASE_BUSY because no database connection was available")
                .register(meterRegistry);
    }

    @Override
    public ModelAndView resolveException(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception exception) {
        if (!isPoolExhaustion(exception) || response.isCommitted()) {
            return null;
        }
        String correlationId = correlationId();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The service is busy. Please retry shortly.");
        problem.setTitle("Service Unavailable");
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("code", CODE);
        problem.setProperty("correlationId", correlationId);
        problem.setProperty("timestamp", Instant.now().toString());
        problem.setProperty("retryAfterSeconds", RETRY_AFTER_SECONDS);
        try {
            response.resetBuffer();
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER_SECONDS));
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            objectMapper.writeValue(response.getOutputStream(), problem);
            log.warn("Database pool exhausted; answered 503 DATABASE_BUSY correlationId={}", correlationId);
        } catch (IOException | IllegalStateException writeFailure) {
            log.warn("Database pool exhausted; could not write the 503 (client gone?) correlationId={}", correlationId);
        }
        // Counted either way: the request was refused for lack of a connection.
        rejections.increment();
        return new ModelAndView();
    }

    static boolean isPoolExhaustion(Throwable exception) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = exception;
        for (int depth = 0; current != null && depth < MAX_CAUSE_DEPTH && seen.add(current); depth++) {
            if (current instanceof CannotGetJdbcConnectionException
                    || current instanceof SQLTransientConnectionException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String correlationId() {
        String value = MDC.get("correlationId");
        return value == null || value.isBlank() ? UUID.randomUUID().toString() : value;
    }
}
