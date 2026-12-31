package io.devflow.gitci.internal;

import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.common.security.AuthenticatedActor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/draft-pr-settings")
class DraftPrSettingsController {
    private final DraftPrSettingsService settings;
    private final GitHubAppOAuthConfig app;

    DraftPrSettingsController(DraftPrSettingsService settings, GitHubAppOAuthConfig app) {
        this.settings = settings;
        this.app = app;
    }

    @GetMapping
    ResponseEntity<DraftPrSettingsService.Settings> get(@PathVariable UUID workspaceId, @PathVariable UUID repositoryId,
            HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(settings.get(actorId(request), workspaceId, repositoryId));
    }

    @PatchMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<DraftPrSettingsService.Settings> update(@PathVariable UUID workspaceId,
            @PathVariable UUID repositoryId, @RequestBody JsonNode body, HttpServletRequest request) {
        UUID actor = actorId(request);
        requireSameOrigin(request, "Origin", app.origin);
        requireSameOrigin(request, "Sec-Fetch-Site", "same-origin");
        if (!body.isObject() || body.size() != 1 || !body.path("enabled").isBoolean()) {
            throw GitCiReadException.validationFailed("Provide an enabled field with a boolean value.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(settings.update(actor, workspaceId, repositoryId, body.get("enabled").booleanValue()));
    }

    private static UUID actorId(HttpServletRequest request) {
        if (request.getUserPrincipal() instanceof Authentication authentication && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthenticatedActor actor) {
            return actor.userId();
        }
        throw GitCiReadException.authenticationRequired();
    }

    private static void requireSameOrigin(HttpServletRequest request, String header, String value) {
        var headers = request.getHeaders(header);
        if (headers.hasMoreElements() && (!value.equals(headers.nextElement()) || headers.hasMoreElements())) {
            throw GitCiReadException.draftAccessDenied();
        }
    }
}
