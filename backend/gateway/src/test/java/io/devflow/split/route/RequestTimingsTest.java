package io.devflow.split.route;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestTimingsTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final RestrictedRouteEnforcementFilter filter = new RestrictedRouteEnforcementFilter(
            new DefaultRestrictedRoutePolicy()).timedBy(new RequestTimings(meters));

    private static MockHttpServletRequest task() {
        return new MockHttpServletRequest("GET", "/api/v1/tasks/11111111-1111-4111-8111-111111111111");
    }

    private long count(String status) {
        var timer = meters.find("http.server.requests")
                .tags("uri", "/api/v1/tasks/{taskId}", "method", "GET", "status", status).timer();
        return timer == null ? 0 : timer.count();
    }

    @Test
    void failedRequestCountsAsServerError() {
        FilterChain broken = (request, response) -> {
            throw new IllegalStateException("broken");
        };

        assertThatThrownBy(() -> filter.doFilter(task(), new MockHttpServletResponse(), broken))
                .isInstanceOf(IllegalStateException.class);
        assertThat(count("500")).isOne();
    }

    @Test
    void asynchronousAnswerIsTimedWhenItEnds() throws Exception {
        var request = task();
        request.setAsyncSupported(true);
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> req.startAsync(req, res));
        assertThat(meters.find("http.server.requests").timer()).isNull();

        response.setStatus(204);
        request.getAsyncContext().complete();
        assertThat(count("204")).isOne();
    }
}
