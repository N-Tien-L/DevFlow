package io.devflow.ai.internal.summary;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.api.TaskSummaryRequest;
import io.devflow.ai.internal.security.AiActorProvider;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST adapter for AI card comment and Git/CI summarization (T-073).
 *
 * <p>No {@code consumes} media type is declared so both an empty POST without {@code Content-Type} and a JSON body
 * (such as {@code {}} or {@code {"workspaceId": "..."}}) reach the service cleanly.
 */
@RestController
@RequestMapping("/api/v1/ai")
public class TaskSummaryController {

    private final AiServiceApi aiService;
    private final AiActorProvider actorProvider;

    public TaskSummaryController(AiServiceApi aiService, AiActorProvider actorProvider) {
        this.aiService = aiService;
        this.actorProvider = actorProvider;
    }

    @PostMapping(path = "/tasks/{taskId}/summary", produces = MediaType.APPLICATION_JSON_VALUE)
    public TaskSummaryProposal summarizeTask(
            @PathVariable("taskId") UUID taskId,
            @RequestBody(required = false) TaskSummaryRequest request) {
        return aiService.summarizeTask(actorProvider.requireUserId(), taskId, request);
    }
}
