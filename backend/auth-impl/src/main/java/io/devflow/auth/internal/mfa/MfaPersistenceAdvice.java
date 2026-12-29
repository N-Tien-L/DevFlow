package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.BrowserSessionController;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.AuthMutationTransaction;
import jakarta.persistence.PersistenceException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {MfaController.class, MfaChallengeController.class,
        BrowserSessionController.class})
class MfaPersistenceAdvice {

    private static final int RETRY_AFTER_SECONDS = 2;

    private static final Logger log = LoggerFactory.getLogger(MfaPersistenceAdvice.class);

    private final AuthMetrics metrics;

    MfaPersistenceAdvice(AuthMetrics metrics) {
        this.metrics = metrics;
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, PersistenceException.class})
    ResponseEntity<ProblemDetail> handlePersistenceFailure(Exception failure, HttpServletRequest request) {
        if (request.getRequestURI().endsWith("/challenge/verify")) {
            metrics.mfaSignIn("persistence_failed");
        }
        boolean retryable = AuthMutationTransaction.isRetryable(failure);
        String correlationId = MDC.get("correlationId");
        log.warn("Auth transaction failed retryable={} correlationId={}", retryable, correlationId);
        HttpStatus status = retryable ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.INTERNAL_SERVER_ERROR;
        String detail = retryable ? "The database is temporarily unavailable. Try again shortly."
                : "An unexpected internal error occurred. Please try again later.";
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", retryable ? "DATABASE_BUSY" : "INTERNAL_ERROR");
        problem.setProperty("correlationId", correlationId);
        problem.setInstance(URI.create(request.getRequestURI()));
        var response = ResponseEntity.status(status).cacheControl(CacheControl.noStore());
        if (retryable) {
            problem.setProperty("retryAfterSeconds", RETRY_AFTER_SECONDS);
            response.header(HttpHeaders.RETRY_AFTER, Integer.toString(RETRY_AFTER_SECONDS));
        }
        return response.body(problem);
    }

}
