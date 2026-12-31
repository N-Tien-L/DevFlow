package io.devflow.ai.internal.assistant;

import io.devflow.ai.api.AssistantActionRequest;
import io.devflow.ai.api.AssistantActionResponse;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ai")
public class AssistantController {

    private final AssistantService assistant;
    private final AiActorProvider actorProvider;

    public AssistantController(AssistantService assistant, AiActorProvider actorProvider) {
        this.assistant = assistant;
        this.actorProvider = actorProvider;
    }

    @PostMapping("/tasks/{taskId}/assistant-actions")
    public AssistantActionResponse act(@PathVariable("taskId") UUID taskId,
            @RequestBody @Valid AssistantActionRequest request) {
        return assistant.act(actorProvider.requireUserId(), taskId, request);
    }
}
