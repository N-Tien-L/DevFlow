package io.devflow.auth.internal.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

class GlobalExceptionHandlerRetryAfterTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void onlyABusyDatabaseTellsWhenToTryAgain() {
        var busy = handler.handleAuthProblem(new AuthProblemException(HttpStatus.SERVICE_UNAVAILABLE, "DATABASE_BUSY",
                "Busy"), new MockHttpServletRequest());
        assertThat(busy.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        assertThat(busy.getBody().getProperties()).containsEntry("retryAfterSeconds", 2L);

        var other = handler.handleAuthProblem(new AuthProblemException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                "Invalid"), new MockHttpServletRequest());
        assertThat(other.getHeaders().containsKey(HttpHeaders.RETRY_AFTER)).isFalse();
        assertThat(other.getBody().getProperties()).doesNotContainKey("retryAfterSeconds");
    }
}
