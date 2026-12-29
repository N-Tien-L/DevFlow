package io.devflow.ai.internal.fix;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.SuggestedFix;
import io.devflow.ai.api.SuggestedFixRequest;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST adapter for AI suggested fixes (T-060 D3/O5). Requires a JWT (enforced by the Auth module's filter chain).
 *
 * <p>No {@code consumes} is declared on purpose: the body is optional, so both an empty POST without a
 * {@code Content-Type} and a {@code {} } JSON body must reach the service. The workspace is never taken from the
 * request — it is resolved from {@code taskId} through Board, then authorized.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class SuggestedFixController {

    private final AiServiceApi aiService;
    private final AiActorProvider actorProvider;

    public SuggestedFixController(AiServiceApi aiService, AiActorProvider actorProvider) {
        this.aiService = aiService;
        this.actorProvider = actorProvider;
    }

    @PostMapping(path = "/tasks/{taskId}/suggested-fix", produces = MediaType.APPLICATION_JSON_VALUE)
    public SuggestedFix suggestFix(
            @PathVariable("taskId") UUID taskId,
            @RequestBody(required = false) @Valid SuggestedFixRequest request) {
        return aiService.suggestedFix(actorProvider.requireUserId(), taskId, request);
    }
}
