package io.devflow.gitci.internal;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.common.security.AuthenticatedActor;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/v1/gitci/tasks/{taskId}/draft-pr-previews")
class DraftPrPublishController {
    private static final String BROWSER = "__Host-df-app-browser";
    private static final String GRANT = "__Host-df-app-grant";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern OPAQUE = Pattern.compile("[a-zA-Z0-9_-]{43}");

    private final DraftPrPublishService service;
    private final GitHubAppOAuthConfig oauth;

    DraftPrPublishController(DraftPrPublishService service, GitHubAppOAuthConfig oauth) {
        this.service = service;
        this.oauth = oauth;
    }

    @PostMapping(value = "/{previewId}/confirm", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DraftPrPublishService.View> confirm(@PathVariable UUID taskId,
            @PathVariable UUID previewId, @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        UUID actorId = actorId(request);
        requireSameOrigin(request, "Origin", oauth.origin);
        requireSameOrigin(request, "Sec-Fetch-Site", "same-origin");
        String digest = digest(body);
        String browser = mutationCookie(request, BROWSER);
        String grant = mutationCookie(request, GRANT);
        return response(HttpStatus.OK).body(
                service.confirm(actorId, taskId, previewId, digest, browser, grant));
    }

    @PostMapping(value = "/{previewId}/resume", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DraftPrPublishService.View> resume(@PathVariable UUID taskId,
            @PathVariable UUID previewId, @RequestBody(required = false) JsonNode body,
            HttpServletRequest request) {
        UUID actorId = actorId(request);
        requireSameOrigin(request, "Origin", oauth.origin);
        requireSameOrigin(request, "Sec-Fetch-Site", "same-origin");
        String digest = digest(body);
        String browser = mutationCookie(request, BROWSER);
        String grant = mutationCookie(request, GRANT);
        return response(HttpStatus.OK).body(
                service.resume(actorId, taskId, previewId, digest, browser, grant));
    }

    @GetMapping("/latest")
    ResponseEntity<DraftPrPublishService.Latest> latest(@PathVariable UUID taskId, HttpServletRequest request) {
        UUID actorId = actorId(request);
        requireSameOrigin(request, "Origin", oauth.origin);
        requireSameOrigin(request, "Sec-Fetch-Site", "same-origin");
        DraftPrPublishService.Latest latest = service.latest(actorId, taskId);
        return latest == null ? response(HttpStatus.NO_CONTENT).build() : response(HttpStatus.OK).body(latest);
    }

    @GetMapping("/{previewId}/status")
    ResponseEntity<DraftPrPublishService.View> status(@PathVariable UUID taskId,
            @PathVariable UUID previewId, HttpServletRequest request) {
        UUID actorId = actorId(request);
        requireSameOrigin(request, "Origin", oauth.origin);
        requireSameOrigin(request, "Sec-Fetch-Site", "same-origin");
        String browser = optionalCookie(request, BROWSER);
        String grant = optionalCookie(request, GRANT);
        DraftPrPublishService.View view = browser != null && grant != null
                ? service.status(actorId, taskId, previewId, browser, grant)
                : service.status(actorId, taskId, previewId);
        return response(HttpStatus.OK).body(view);
    }

    private static UUID actorId(HttpServletRequest request) {
        if (request.getUserPrincipal() instanceof Authentication authentication
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedActor actor) {
            return actor.userId();
        }
        throw GitCiReadException.authenticationRequired();
    }

    private static void requireSameOrigin(HttpServletRequest request, String header, String value) {
        var values = request.getHeaders(header);
        if (values.hasMoreElements()
                && (!value.equals(values.nextElement()) || values.hasMoreElements())) {
            throw GitCiReadException.draftAccessDenied();
        }
    }

    private static String digest(JsonNode body) {
        if (body == null || !body.isObject() || body.size() != 1
                || !body.path("digest").isTextual()) {
            throw GitCiReadException.validationFailed(
                    "Provide only a lowercase hexadecimal digest.");
        }
        String value = body.get("digest").textValue();
        if (!DIGEST.matcher(value).matches()) {
            throw GitCiReadException.validationFailed(
                    "Provide only a lowercase hexadecimal digest.");
        }
        return value;
    }

    private static String mutationCookie(HttpServletRequest request, String name) {
        String value = optionalCookie(request, name);
        if (value == null && request.getCookies() != null) {
            for (Cookie candidate : request.getCookies()) {
                if (name.equals(candidate.getName())) {
                    throw GitCiReadException.draftGrantRequired();
                }
            }
        }
        return value;
    }

    private static String optionalCookie(HttpServletRequest request, String name) {
        String value = null;
        if (request.getCookies() != null) {
            for (Cookie candidate : request.getCookies()) {
                if (!name.equals(candidate.getName())) {
                    continue;
                }
                if (value != null) {
                    return null;
                }
                value = candidate.getValue();
            }
        }
        return value != null && OPAQUE.matcher(value).matches() ? value : null;
    }

    private static ResponseEntity.BodyBuilder response(HttpStatusCode status) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("Referrer-Policy", "no-referrer");
    }

    @ExceptionHandler(GitCiReadException.class)
    ResponseEntity<ProblemDetail> handleControlled(GitCiReadException failure) {
        return problem(failure.status(), failure.code(), failure.retryAfterSeconds());
    }

    @ExceptionHandler(DraftPrPreviewException.class)
    ResponseEntity<ProblemDetail> handlePreview(DraftPrPreviewException failure) {
        return problem(failure.status(), failure.code(), failure.retryAfterSeconds());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnexpected(Exception failure) {
        if (failure instanceof HttpMessageNotReadableException
                || failure instanceof MethodArgumentTypeMismatchException) {
            return problem(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", null);
        }
        if (failure instanceof ErrorResponse error
                && error.getStatusCode().is4xxClientError()) {
            return problem(error.getStatusCode(), "VALIDATION_FAILED", null);
        }
        LoggerFactory.getLogger(DraftPrPublishController.class).warn(
                "Draft PR publish unavailable correlationId={} exceptionType={}",
                MDC.get("correlationId"), failure.getClass().getSimpleName());
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "DRAFT_PR_PUBLISH_UNAVAILABLE", null);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatusCode status,
            String code, Long retryAfter) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(
                status, "Draft PR publish request could not be completed.");
        detail.setProperty("code", code);
        ResponseEntity.BodyBuilder builder = response(status);
        if (retryAfter != null && retryAfter > 0) {
            builder.header(HttpHeaders.RETRY_AFTER, Long.toString(retryAfter));
        }
        return builder.body(detail);
    }
}
