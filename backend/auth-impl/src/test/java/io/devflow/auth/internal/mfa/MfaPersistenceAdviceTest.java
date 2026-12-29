package io.devflow.auth.internal.mfa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.devflow.auth.internal.support.AuthMetrics;
import java.sql.SQLException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

class MfaPersistenceAdviceTest {

    @ParameterizedTest
    @CsvSource({"57014,503,DATABASE_BUSY", "57P01,503,DATABASE_BUSY", "40001,503,DATABASE_BUSY",
            "23514,500,INTERNAL_ERROR", "08007,500,INTERNAL_ERROR"})
    void classifiesWrappedFailuresWithoutRetryingIntegrityOrUnknownResolution(
            String state, int status, String code) {
        var advice = new MfaPersistenceAdvice(mock(AuthMetrics.class));
        var failure = new QueryTimeoutException("request wrapper", new SQLException("private detail", state));
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/me/mfa/enrollment/confirm");
        var response = advice.handlePersistenceFailure(failure, request);
        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo(status == 503 ? "2" : null);
        assertThat(response.getBody().getProperties()).containsEntry("code", code);
        assertThat(response.getBody().getDetail()).doesNotContain("private detail");
    }
}
