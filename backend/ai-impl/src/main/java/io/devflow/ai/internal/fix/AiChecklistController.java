package io.devflow.ai.internal.fix;

import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.api.AiChecklistRequest;
import io.devflow.ai.api.AiServiceApi;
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
 * REST adapter for AI checklist proposals (T-060 D2). Requires a JWT (enforced by the Auth module's filter chain) and
 * returns a proposal only: persisting items stays the user's confirmed call to the Board checklist endpoint.
 *
 * <p>No {@code consumes} is declared on purpose: the body is optional, so both an empty POST without a
 * {@code Content-Type} and a {@code {} } JSON body must reach the service. The workspace is never taken from the
 * request — it is resolved from {@code taskId} through Board, then authorized.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class AiChecklistController {

    private final AiServiceApi aiService;
    private final AiActorProvider actorProvider;

    public AiChecklistController(AiServiceApi aiService, AiActorProvider actorProvider) {
        this.aiService = aiService;
        this.actorProvider = actorProvider;
    }

    @PostMapping(path = "/tasks/{taskId}/checklist", produces = MediaType.APPLICATION_JSON_VALUE)
    public AiChecklistProposal proposeChecklist(
            @PathVariable("taskId") UUID taskId,
            @RequestBody(required = false) @Valid AiChecklistRequest request) {
        return aiService.proposeChecklist(actorProvider.requireUserId(), taskId, request);
    }
}
