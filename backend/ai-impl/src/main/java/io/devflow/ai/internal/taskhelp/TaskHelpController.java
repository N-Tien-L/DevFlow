package io.devflow.ai.internal.taskhelp;

import io.devflow.ai.api.SavedTaskSummary;
import io.devflow.ai.api.TaskBlockers;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Help in one task. The caller must be a member of the workspace of the task. */
@RestController
@RequestMapping("/api/v1/ai/tasks/{taskId}")
public class TaskHelpController {
    private final TaskBlockersService blockers;
    private final SavedTaskSummaryService summaries;
    private final AiActorProvider actor;

    public TaskHelpController(TaskBlockersService blockers, SavedTaskSummaryService summaries, AiActorProvider actor) {
        this.blockers = blockers;
        this.summaries = summaries;
        this.actor = actor;
    }

    @GetMapping("/blockers")
    public TaskBlockers blockers(@PathVariable UUID taskId) {
        return blockers.blockers(actor.requireUserId(), taskId);
    }

    @GetMapping("/saved-summary")
    public SavedTaskSummary summary(@PathVariable UUID taskId,
            @RequestParam @Pattern(regexp = "en|vi", message = "language must be en or vi") String language) {
        return summaries.read(actor.requireUserId(), taskId, language);
    }

    @PostMapping("/saved-summary")
    public SavedTaskSummary summarize(@PathVariable UUID taskId, @Valid @RequestBody SavedTaskSummary.Request request) {
        return summaries.make(actor.requireUserId(), taskId, request.language());
    }
}
