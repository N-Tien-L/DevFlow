package io.devflow.notification.internal;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.dao.DataAccessException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {NotificationController.class, NotificationSettingsController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class NotificationExceptionHandler {
    @ExceptionHandler(NotificationException.class)
    public ResponseEntity<ProblemDetail> handle(NotificationException exception, HttpServletRequest request) {
        var response = ResponseEntity.status(exception.status());
        if (exception.retryAfter() != null) { response.header("Retry-After", exception.retryAfter().toString()); }
        var body = problem(exception.status(), exception.getMessage(), request);
        if (exception instanceof NotificationException.InvalidZone) {
            body.setProperty("errors", java.util.Map.of("zoneId", exception.getMessage()));
        }
        return response.body(body);
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
            MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class})
    public ResponseEntity<ProblemDetail> invalid(Exception exception, HttpServletRequest request) {
        var body = problem(400, "Invalid notification request parameters.", request);
        if (exception instanceof MethodArgumentNotValidException validation) {
            var errors = new java.util.LinkedHashMap<String, String>();
            var result = validation.getBindingResult();
            if (result.hasFieldErrors("zoneId")) errors.put("zoneId", "Choose a valid IANA time zone.");
            if (result.hasFieldErrors("digestTime")) errors.put("digestTime", "Use 24-hour time in HH:mm format.");
            if (!errors.isEmpty()) body.setProperty("errors", errors);
        }
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler({DataAccessException.class, TransactionTimedOutException.class})
    public ResponseEntity<ProblemDetail> unavailable(HttpServletRequest request) {
        return ResponseEntity.status(503).header("Retry-After", "5")
                .body(problem(503, "Notification data is unavailable.", request));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> unexpected(Exception exception, HttpServletRequest request) {
        org.slf4j.LoggerFactory.getLogger(getClass()).error("Notification API failed exceptionType={}",
                exception.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(problem(500, "Notification service unavailable.", request));
    }

    private static ProblemDetail problem(int status, String detail, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(status), detail);
        problem.setProperty("code", switch (status) {
            case 400 -> "INVALID_NOTIFICATION_REQUEST";
            case 401 -> "AUTHENTICATION_REQUIRED";
            case 404 -> "NOTIFICATION_NOT_FOUND";
            case 409 -> "NOTIFICATION_PREFERENCES_CONFLICT";
            case 429 -> "NOTIFICATION_RATE_LIMITED";
            default -> "NOTIFICATION_UNAVAILABLE";
        });
        problem.setInstance(URI.create(request.getRequestURI()));
        String correlationId = org.slf4j.MDC.get("correlationId");
        if (correlationId != null) { problem.setProperty("correlationId", correlationId); }
        return problem;
    }
}
