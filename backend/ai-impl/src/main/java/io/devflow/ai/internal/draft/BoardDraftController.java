package io.devflow.ai.internal.draft;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.api.BoardDraftRequest;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST adapter for AI board draft proposals (T-073). Read-only: nothing is persisted until the user submits a
 * reviewed payload to Board's atomic save endpoint.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class BoardDraftController {

    private final AiServiceApi aiService;
    private final AiActorProvider actorProvider;

    public BoardDraftController(AiServiceApi aiService, AiActorProvider actorProvider) {
        this.aiService = aiService;
        this.actorProvider = actorProvider;
    }

    @PostMapping(path = "/board-drafts", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public BoardDraftProposal proposeBoardDraft(@Valid @RequestBody BoardDraftRequest request) {
        return aiService.proposeBoardDraft(actorProvider.requireUserId(), request.workspaceId(),
                request.description());
    }
}
