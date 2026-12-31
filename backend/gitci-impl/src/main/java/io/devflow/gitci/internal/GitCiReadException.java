package io.devflow.gitci.internal;

import org.springframework.http.HttpStatus;

/** Controlled domain error raised by authenticated GitCI read endpoints. */
final class GitCiReadException extends RuntimeException {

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

    static GitCiReadException authenticationRequired() {
        return new GitCiReadException(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_REQUIRED",
                "Authentication is required to access Git & CI data.", null);
    }

    static GitCiReadException workspaceNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "WORKSPACE_NOT_FOUND",
                "The requested workspace does not exist or is not accessible.", null);
    }

    static GitCiReadException workspaceAdminRequired() {
        return new GitCiReadException(HttpStatus.FORBIDDEN, "WORKSPACE_ADMIN_REQUIRED",
                "Workspace OWNER or ADMIN role is required for Git outbox operations.", null);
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

    static GitCiReadException unavailable() {
        return new GitCiReadException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "Git & CI read service is temporarily unavailable.", null);
    }

    static GitCiReadException repositoryNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "REPOSITORY_NOT_FOUND",
                "The requested repository connection does not exist or is not accessible.", null);
    }

    static GitCiReadException draftAccessDenied() {
        return new GitCiReadException(HttpStatus.FORBIDDEN, "DRAFT_PR_ACCESS_DENIED",
                "The current session does not have the required Draft PR access.", null);
    }

    static GitCiReadException draftDisabled() {
        return new GitCiReadException(HttpStatus.CONFLICT, "DRAFT_PR_DISABLED",
                "Draft PRs require deployment enablement and an active, opted-in GitHub App repository.", null);
    }

    static GitCiReadException draftIneligible() {
        return new GitCiReadException(HttpStatus.CONFLICT, "DRAFT_PR_INELIGIBLE",
                "Draft PRs require a failed GitHub Actions attempt linked to the task's board and repository.", null);
    }

    static GitCiReadException draftGrantRequired() {
        return new GitCiReadException(HttpStatus.FORBIDDEN, "DRAFT_PR_GRANT_REQUIRED",
                "Authorize GitHub for this task and repository to continue.", null);
    }

    static GitCiReadException draftStale() {
        return new GitCiReadException(HttpStatus.CONFLICT, "DRAFT_PREVIEW_STALE",
                "Draft PR settings or scope changed. Request a new preview.", null);
    }

    static GitCiReadException draftProvider(GitHubAppOAuthService.Failure failure) {
        if (failure.status == 403) return draftAccessDenied();
        return new GitCiReadException(HttpStatus.valueOf(failure.status), failure.code,
                "GitHub could not verify Draft PR access for this repository.",
                failure.retry > 0 ? (long) failure.retry : null);
    }

    static GitCiReadException failureNotFound() {
        return new GitCiReadException(HttpStatus.NOT_FOUND, "CI_FAILURE_NOT_FOUND",
                "The requested CI failure does not exist or is not accessible.", null);
    }

    static GitCiReadException failureIneligible() {
        return new GitCiReadException(HttpStatus.CONFLICT, "CI_FAILURE_CLUSTER_INELIGIBLE",
                "The requested CI failure is ineligible for clustering.", null);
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
