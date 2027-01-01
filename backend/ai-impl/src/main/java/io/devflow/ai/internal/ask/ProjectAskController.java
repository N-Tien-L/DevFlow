package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectExplanation;
import io.devflow.ai.api.ProjectHome;
import io.devflow.ai.api.ProjectQuestionRequest;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** "Ask the project". Read-only; the caller must be a member of the workspace. */
@RestController
@RequestMapping("/api/v1/ai")
public class ProjectAskController {
    private final ProjectAskService service;
    private final AiActorProvider actor;

    public ProjectAskController(ProjectAskService service, AiActorProvider actor) {
        this.service = service;
        this.actor = actor;
    }

    @GetMapping("/project-home")
    public ProjectHome home(@RequestParam UUID workspaceId, @RequestParam(required = false) UUID boardId,
            @RequestParam(required = false) String timeZone) {
        return service.home(actor.requireUserId(), workspaceId, boardId, timeZone);
    }

    @PostMapping("/project-questions")
    public ProjectAnswer ask(@Valid @RequestBody ProjectQuestionRequest request) {
        return service.answer(actor.requireUserId(), request);
    }

    @PostMapping("/project-questions/explanation")
    public ProjectExplanation explain(@Valid @RequestBody ProjectQuestionRequest request) {
        return service.explain(actor.requireUserId(), request);
    }
}
