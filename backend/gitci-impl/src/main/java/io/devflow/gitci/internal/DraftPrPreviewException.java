package io.devflow.gitci.internal;

import org.springframework.http.HttpStatus;

final class DraftPrPreviewException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Long retryAfterSeconds;

    private DraftPrPreviewException(HttpStatus status, String code, String message, Long retryAfterSeconds) {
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

    static DraftPrPreviewException unusable() {
        return new DraftPrPreviewException(HttpStatus.UNPROCESSABLE_ENTITY, "DRAFT_PATCH_UNUSABLE",
                "The proposed patch cannot be applied safely.", null);
    }

    static DraftPrPreviewException conflict() {
        return new DraftPrPreviewException(HttpStatus.CONFLICT, "DRAFT_PR_CONFLICT",
                "A draft operation already owns this preview.", null);
    }

    static DraftPrPreviewException providerRejected() {
        return new DraftPrPreviewException(HttpStatus.CONFLICT, "DRAFT_PR_PROVIDER_REJECTED",
                "GitHub rejected the requested draft publication. Inspect the operation status before retrying.",
                null);
    }

    static DraftPrPreviewException previewNotFound() {
        return new DraftPrPreviewException(HttpStatus.NOT_FOUND, "DRAFT_PR_PREVIEW_NOT_FOUND",
                "The requested draft preview does not exist or is not accessible.", null);
    }

    static DraftPrPreviewException aiUnavailable() {
        return new DraftPrPreviewException(HttpStatus.SERVICE_UNAVAILABLE, "DRAFT_PR_AI_UNAVAILABLE",
                "Suggested fix generation is temporarily unavailable.", null);
    }

    static DraftPrPreviewException aiRateLimited(long retryAfterSeconds) {
        return new DraftPrPreviewException(HttpStatus.TOO_MANY_REQUESTS, "DRAFT_PR_AI_RATE_LIMITED",
                "Suggested fix generation is temporarily rate limited.", retryAfterSeconds);
    }

    static DraftPrPreviewException providerRateLimited(long retryAfterSeconds) {
        return new DraftPrPreviewException(HttpStatus.TOO_MANY_REQUESTS, "GITHUB_APP_RATE_LIMITED",
                "GitHub is temporarily rate limiting requests.", retryAfterSeconds);
    }

    static DraftPrPreviewException unavailable() {
        return unavailable(null);
    }

    static DraftPrPreviewException unavailable(Long retryAfterSeconds) {
        return new DraftPrPreviewException(HttpStatus.SERVICE_UNAVAILABLE, "DRAFT_PR_PREVIEW_UNAVAILABLE",
                "Draft preview generation is temporarily unavailable.", retryAfterSeconds);
    }
}
