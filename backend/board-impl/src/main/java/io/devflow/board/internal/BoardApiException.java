package io.devflow.board.internal;

import org.springframework.http.HttpStatus;

/** Safe, typed error returned by the Board REST API. */
public final class BoardApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Long retryAfterSeconds;

    private BoardApiException(HttpStatus status, String code, String message, Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public static BoardApiException authenticationRequired() {
        return new BoardApiException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
                "A valid access token is required.", null);
    }

    public static BoardApiException forbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "WORKSPACE_ACCESS_DENIED",
                "You do not have access to this workspace.", null);
    }

    public static BoardApiException notFound() {
        return new BoardApiException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND",
                "The requested resource was not found.", null);
    }

    public static BoardApiException badRequest(String code, String detail) {
        return new BoardApiException(HttpStatus.BAD_REQUEST, code, detail, null);
    }

    public static BoardApiException payloadTooLarge(String code, String detail) {
        return new BoardApiException(HttpStatus.PAYLOAD_TOO_LARGE, code, detail, null);
    }

    public static BoardApiException serviceUnavailable(String code, String detail) {
        return new BoardApiException(HttpStatus.SERVICE_UNAVAILABLE, code, detail, null);
    }

    public static BoardApiException preconditionRequired() {
        return new BoardApiException(HttpStatus.PRECONDITION_REQUIRED, "PRECONDITION_REQUIRED",
                "Fetch the latest task before saving changes.", null);
    }

    public static BoardApiException preconditionFailed() {
        return new BoardApiException(HttpStatus.PRECONDITION_FAILED, "TASK_CHANGED",
                "This task changed after you opened it. Reload it before saving.", null);
    }

    public static BoardApiException commentChanged() {
        return new BoardApiException(HttpStatus.PRECONDITION_FAILED, "COMMENT_CHANGED",
                "This comment has changed. Reload it before trying again.", null);
    }

    public static BoardApiException commentForbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "COMMENT_ACCESS_DENIED",
                "You do not have permission to change this comment.", null);
    }

    public static BoardApiException filterPresetForbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "FILTER_PRESET_FORBIDDEN",
                "Only workspace admins or owners can manage board-level filter presets.", null);
    }

    public static BoardApiException automationForbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "AUTOMATION_FORBIDDEN",
                "Only workspace admins or owners can manage board automation rules.", null);
    }

    public static BoardApiException taskTemplateForbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "TASK_TEMPLATE_FORBIDDEN",
                "Only workspace admins or owners can manage board task templates.", null);
    }

    public static BoardApiException recurringTaskForbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "RECURRING_TASK_FORBIDDEN",
                "Only workspace admins or owners can manage recurring task schedules.", null);
    }

    public static BoardApiException customFieldForbidden() {
        return new BoardApiException(HttpStatus.FORBIDDEN, "CUSTOM_FIELD_FORBIDDEN",
                "Only workspace admins or owners can manage board custom fields.", null);
    }

    public static BoardApiException conflict(String code, String detail) {
        return new BoardApiException(HttpStatus.CONFLICT, code, detail, null);
    }

    public static BoardApiException unprocessableEntity(String code, String detail) {
        return new BoardApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, detail, null);
    }

    public static BoardApiException invalidAssignee() {
        return badRequest("INVALID_ASSIGNEE", "assigneeId must identify a member of this workspace.");
    }

    public static BoardApiException assigneeLimitExceeded() {
        return badRequest("ASSIGNEE_LIMIT_EXCEEDED", "A task can have at most 10 assignees.");
    }

    public static BoardApiException boardArchived() {
        return conflict("BOARD_ARCHIVED", "Restore the board before changing its tasks.");
    }

    public static BoardApiException exportTooLarge() {
        return new BoardApiException(HttpStatus.PAYLOAD_TOO_LARGE, "EXPORT_TOO_LARGE",
                "This board holds too much text to export. Archive some tasks or shorten long values and try again.",
                null);
    }

    public static BoardApiException unavailable() {
        return new BoardApiException(HttpStatus.SERVICE_UNAVAILABLE, "PERMISSION_CHECK_UNAVAILABLE",
                "Workspace access could not be verified. Please try again.", null);
    }

    public static BoardApiException discoveryUnavailable() {
        return new BoardApiException(HttpStatus.SERVICE_UNAVAILABLE, "DISCOVERY_UNAVAILABLE",
                "Task discovery is temporarily unavailable. Please try again.", null);
    }

    public static BoardApiException rateLimited(long retryAfterSeconds) {
        return new BoardApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
                "Too many board changes. Please try again later.", retryAfterSeconds);
    }

    public static BoardApiException discoveryRateLimited(long retryAfterSeconds) {
        return new BoardApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
                "Too many search requests. Please try again later.", retryAfterSeconds);
    }

    /** The same refusal for one item of a request, such as {@code tasks[1]}. */
    BoardApiException at(String item) {
        return new BoardApiException(status, code, item + ": " + getMessage(), retryAfterSeconds);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
