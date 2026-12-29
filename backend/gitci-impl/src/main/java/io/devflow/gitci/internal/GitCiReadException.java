package io.devflow.gitci.internal;

import org.springframework.http.HttpStatus;

/** Controlled domain error raised by authenticated GitCI read endpoints. */
public final class GitCiReadException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Long retryAfterSeconds;

    private GitCiReadException(HttpStatus status, String code, String message, Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    HttpStatus status() {
        return status;
    }

    String code() {
        return code;
    }

    Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static GitCiReadException authenticationRequired() {
        return new GitCiReadException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
                "Authentication is required to access Git & CI data.", null);
    }

    static GitCiReadException workspaceNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND",
                "The requested workspace does not exist or is not accessible.", null);
    }

    static GitCiReadException workspaceAdminRequired() {
        return new GitCiReadException(HttpStatus.FORBIDDEN, "WORKSPACE_ADMIN_REQUIRED",
                "Workspace OWNER or ADMIN role is required for this action.", null);
    }

    static GitCiReadException workspaceOwnerRequired() {
        return new GitCiReadException(HttpStatus.FORBIDDEN, "WORKSPACE_OWNER_REQUIRED",
                "Workspace OWNER role is required to test or disconnect a repository.", null);
    }

    static GitCiReadException taskNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "TASK_NOT_FOUND",
                "The requested task does not exist or is not accessible.", null);
    }

    static GitCiReadException pullRequestNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "PULL_REQUEST_NOT_FOUND",
                "The requested pull request is not linked to this task.", null);
    }

    static GitCiReadException outboxEventNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "OUTBOX_EVENT_NOT_FOUND",
                "No FAILED outbox event matching the requested ID was found in this workspace.", null);
    }

    static GitCiReadException validationFailed(String message) {
        return new GitCiReadException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, null);
    }

    static GitCiReadException rateLimited(long retryAfterSeconds) {
        return new GitCiReadException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED",
                "Too many Git & CI read requests. Please retry shortly.", retryAfterSeconds);
    }

    public static GitCiReadException unavailable() {
        return new GitCiReadException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "Git & CI read service is temporarily unavailable.", null);
    }

    static GitCiReadException repositoryNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND",
                "The requested repository connection does not exist or is not accessible.", null);
    }

    static GitCiReadException failureNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "CI_FAILURE_NOT_FOUND",
                "The requested CI failure does not exist or is not accessible.", null);
    }

    static GitCiReadException failureIneligible() {
        return new GitCiReadException(HttpStatus.CONFLICT, "CI_FAILURE_CLUSTER_INELIGIBLE",
                "The requested CI failure is ineligible for clustering.", null);
    }

    static GitCiReadException failureNotGrouped() {
        return new GitCiReadException(HttpStatus.CONFLICT, "CI_FAILURE_NOT_GROUPED",
                "This CI failure has no failure group, so a fix cannot be saved for it.", null);
    }

    static GitCiReadException resolutionsDisabled() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "CI_RESOLUTIONS_DISABLED",
                "Saving how CI failures were solved is turned off.", null);
    }

    static GitCiReadException resolutionNotYours() {
        return new GitCiReadException(HttpStatus.FORBIDDEN, "CI_RESOLUTION_NOT_YOURS",
                "Only the author, an OWNER or an ADMIN can change this text.", null);
    }

    static GitCiReadException resolutionChanged() {
        return new GitCiReadException(HttpStatus.CONFLICT, "CI_RESOLUTION_CHANGED",
                "This text has changed since you read it. Load it again.", null);
    }

    static GitCiReadException resolutionApproved() {
        return new GitCiReadException(HttpStatus.CONFLICT, "CI_RESOLUTION_APPROVED",
                "An approved text cannot be changed. An OWNER or ADMIN can withdraw it.", null);
    }

    static GitCiReadException clusterUnavailable() {
        return new GitCiReadException(HttpStatus.SERVICE_UNAVAILABLE, "CI_FAILURE_CLUSTER_UNAVAILABLE",
                "CI failure clustering is temporarily unavailable.", null);
    }

    static GitCiReadException repositoryAlreadyConnected() {
        return new GitCiReadException(HttpStatus.CONFLICT, "REPOSITORY_ALREADY_CONNECTED",
                "This GitHub repository is already connected.", null);
    }

    static GitCiReadException repositorySecretNotManaged() {
        return new GitCiReadException(HttpStatus.CONFLICT, "REPOSITORY_SECRET_NOT_MANAGED",
                "This legacy connection uses deployment-managed secrets and cannot be rotated here.", null);
    }

    static GitCiReadException boardNotFound() {
        return new GitCiReadException(HttpStatus.BAD_REQUEST, "BOARD_NOT_IN_WORKSPACE",
                "The selected board does not belong to the requested workspace.", null);
    }

    static GitCiReadException callbackUnavailable() {
        return new GitCiReadException(HttpStatus.SERVICE_UNAVAILABLE, "CALLBACK_URL_UNAVAILABLE",
                "Repository onboarding is unavailable until a public callback URL is configured.", null);
    }

    static GitCiReadException secretStorageUnavailable() {
        return new GitCiReadException(HttpStatus.SERVICE_UNAVAILABLE, "SECRET_STORAGE_UNAVAILABLE",
                "Repository secret storage is temporarily unavailable.", null);
    }
}
