package io.devflow.split.route;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Records {@code http.server.requests} around the route policy. The gateway answers proxied routes before any
 * handler runs, so the label comes from the route matrix. Every label has a fixed set of values: a caller cannot
 * create a series with a path, a method or an ID.
 */
public final class RequestTimings {
    /** The matched template of the route matrix, set by the route filter. */
    static final String ROUTE = RequestTimings.class.getName() + ".route";
    private static final Set<String> METHODS = Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");
    /** The buckets of the monolith, with the 200 ms target as one boundary. */
    private static final Duration[] BUCKETS = java.util.stream.LongStream
            .of(5, 10, 25, 50, 100, 150, 200, 300, 500, 1000, 2000, 5000, 10000)
            .mapToObj(Duration::ofMillis).toArray(Duration[]::new);

    private final MeterRegistry meters;

    public RequestTimings(MeterRegistry meters) {
        this.meters = Objects.requireNonNull(meters, "meters must not be null");
    }

    void time(HttpServletRequest request, HttpServletResponse response, FilterChain next)
            throws ServletException, IOException {
        long started = System.nanoTime();
        boolean failed = true;
        try {
            next.doFilter(request, response);
            failed = false;
        } finally {
            if (failed) {
                // The container sets 500 only after this filter has ended.
                record(request, 500, started);
            } else if (request.isAsyncStarted()) {
                recordOnCompletion(request, response, started);
            } else {
                record(request, response.getStatus(), started);
            }
        }
    }

    private void recordOnCompletion(HttpServletRequest request, HttpServletResponse response, long started) {
        request.getAsyncContext().addListener(new AsyncListener() {
            @Override
            public void onComplete(AsyncEvent event) {
                record(request, response.getStatus(), started);
            }

            @Override
            public void onStartAsync(AsyncEvent event) {
                event.getAsyncContext().addListener(this);
            }

            @Override
            public void onTimeout(AsyncEvent event) {
                // onComplete follows.
            }

            @Override
            public void onError(AsyncEvent event) {
                // onComplete follows.
            }
        });
    }

    private void record(HttpServletRequest request, int status, long started) {
        Timer.builder("http.server.requests")
                .tag("method", METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER")
                .tag("uri", uri(request))
                .tag("status", Integer.toString(status))
                .tag("outcome", outcome(status))
                .serviceLevelObjectives(BUCKETS)
                .register(meters)
                .record(System.nanoTime() - started, java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    private static String uri(HttpServletRequest request) {
        if (request.getAttribute(ROUTE) instanceof String route) {
            return route;
        }
        // Handler patterns come from our own mappings. "/**" is the static resource fallback for any path.
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null || "/**".equals(pattern.toString()) ? "UNKNOWN" : pattern.toString();
    }

    private static String outcome(int status) {
        return switch (status / 100) {
            case 1 -> "INFORMATIONAL";
            case 2 -> "SUCCESS";
            case 3 -> "REDIRECTION";
            case 4 -> "CLIENT_ERROR";
            case 5 -> "SERVER_ERROR";
            default -> "UNKNOWN";
        };
    }
}
