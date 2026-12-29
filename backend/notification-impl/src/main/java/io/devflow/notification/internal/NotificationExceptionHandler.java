package io.devflow.notification.internal;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * Per-module RFC 7807 advice (ARCHITECTURE.md Section 10).
 *
 * <p>T-063 Task 2.4 (traps C3/C4): {@link ChatWebhookController} joins the scoped advice, and an
 * exception may now carry an explicit {@code code} through {@link NotificationException#code()}.
 * Existing notification codes stay exactly as they were: the switch below is only consulted when no
 * explicit code is present, and the webhook request paths are the only ones reported as
 * {@code INVALID_WEBHOOK_REQUEST}.
 */
@RestControllerAdvice(assignableTypes = {NotificationController.class, NotificationSettingsController.class,
        NotificationDeviceController.class, ChatWebhookController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class NotificationExceptionHandler {
    private static final String INVALID_WEBHOOK_REQUEST = ChatWebhookException.INVALID_REQUEST;

    @ExceptionHandler(NotificationException.class)
    public ResponseEntity<ProblemDetail> handle(NotificationException exception, HttpServletRequest request) {
        var response = ResponseEntity.status(exception.status());
        if (exception.retryAfter() != null) { response.header("Retry-After", exception.retryAfter().toString()); }
        var body = problem(exception.status(), exception.code(), exception.getMessage(), request);
        if (exception instanceof NotificationException.InvalidZone) {
            body.setProperty("errors", java.util.Map.of("zoneId", exception.getMessage()));
        }
        if (exception instanceof ChatWebhookException webhook && !webhook.errors().isEmpty()) {
            body.setProperty("errors", webhook.errors());
        }
        return response.body(body);
    }

    @ExceptionHandler(NotificationWorkspaceWriteDeniedException.class)
    public ResponseEntity<ProblemDetail> workspaceWriteDenied(
            NotificationWorkspaceWriteDeniedException exception, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(problem(404, null, "Notification target not found.", request));
    }

    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class,
            MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class})
    public ResponseEntity<ProblemDetail> invalid(Exception exception, HttpServletRequest request) {
        boolean webhook = isWebhookRequest(request);
        var body = problem(400, webhook ? INVALID_WEBHOOK_REQUEST : null,
                webhook ? "Invalid chat webhook request." : "Invalid notification request parameters.", request);
        Map<String, String> errors = new LinkedHashMap<>();
        if (exception instanceof MethodArgumentNotValidException validation) {
            var result = validation.getBindingResult();
            if (webhook) {
                // Only the field name and a fixed sentence: never the rejected value (it may be a URL).
                result.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(),
                        webhookMessage(error.getField())));
                if (errors.isEmpty()) { errors.put("body", "The request body is invalid."); }
            } else {
                if (result.hasFieldErrors("zoneId")) errors.put("zoneId", "Choose a valid IANA time zone.");
                if (result.hasFieldErrors("digestTime")) errors.put("digestTime", "Use 24-hour time in HH:mm format.");
                if (result.hasFieldErrors("quietHoursStart")) {
                    errors.put("quietHoursStart", "Use 24-hour time in HH:mm format.");
                }
                if (result.hasFieldErrors("quietHoursEnd")) {
                    errors.put("quietHoursEnd", "Use 24-hour time in HH:mm format.");
                }
                if (result.hasFieldErrors("token")) errors.put("token", "Provide a valid Expo push token.");
                if (result.hasFieldErrors("platform")) errors.put("platform", "Choose IOS or ANDROID.");
                if (result.hasFieldErrors("deviceName")) {
                    errors.put("deviceName", "Use a device name of at most 120 characters.");
                }
            }
        } else if (webhook) {
            errors.put("body", "The request body is invalid.");
        }
        if (!errors.isEmpty()) body.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler({DataAccessException.class, TransactionTimedOutException.class})
    public ResponseEntity<ProblemDetail> unavailable(HttpServletRequest request) {
        return ResponseEntity.status(503).header("Retry-After", "5")
                .body(problem(503, null, "Notification data is unavailable.", request));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> unexpected(Exception exception, HttpServletRequest request) {
        org.slf4j.LoggerFactory.getLogger(getClass()).error("Notification API failed exceptionType={}",
                exception.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(problem(500, null, "Notification service unavailable.",
                request));
    }

    private static boolean isWebhookRequest(HttpServletRequest request) {
        String uri = request == null ? null : request.getRequestURI();
        return uri != null && uri.contains("/webhooks");
    }

    private static String webhookMessage(String field) {
        return switch (field) {
            case "label" -> "Use a label of 1 to 80 characters.";
            case "platform" -> "Choose SLACK, DISCORD or TEAMS.";
            case "events" -> "Choose at least one event family.";
            case "url" -> "Provide a valid HTTPS webhook URL.";
            case "enabled" -> "Provide a boolean enabled flag.";
            default -> "The request body is invalid.";
        };
    }

    private static ProblemDetail problem(int status, String explicitCode, String detail, HttpServletRequest request) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(status), detail);
        problem.setProperty("code", explicitCode != null ? explicitCode : switch (status) {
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
