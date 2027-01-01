package io.devflow.ai.internal.ask;

import io.devflow.ai.api.DeadlineRisks;
import io.devflow.ai.internal.security.AiActorProvider;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Deadline-risk labels for the board cards and the project panel. Read-only; the caller must be a member. */
@RestController
@RequestMapping("/api/v1/ai")
public class DeadlineRiskController {

    private final DeadlineRiskService service;
    private final AiActorProvider actor;

    public DeadlineRiskController(DeadlineRiskService service, AiActorProvider actor) {
        this.service = service;
        this.actor = actor;
    }

    @GetMapping("/deadline-risks")
    public DeadlineRisks risks(@RequestParam UUID workspaceId, @RequestParam(required = false) UUID boardId,
            @RequestParam(required = false) String timeZone) {
        return service.risks(actor.requireUserId(), workspaceId, boardId, timeZone);
    }
}
