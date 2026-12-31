package io.devflow.ai.internal.plan;

import io.devflow.ai.api.TaskPlan;
import io.devflow.ai.api.TaskPlanRequest;
import io.devflow.ai.internal.security.AiActorProvider;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Plans work. Read-only; Board creates the tasks after the user reviewed them. */
@RestController
@RequestMapping("/api/v1/ai")
public class PlanController {
    private final PlanService service;
    private final AiActorProvider actor;

    public PlanController(PlanService service, AiActorProvider actor) {
        this.service = service;
        this.actor = actor;
    }

    @PostMapping("/plans")
    public TaskPlan plan(@Valid @RequestBody TaskPlanRequest request) {
        return service.plan(actor.requireUserId(), request);
    }
}
