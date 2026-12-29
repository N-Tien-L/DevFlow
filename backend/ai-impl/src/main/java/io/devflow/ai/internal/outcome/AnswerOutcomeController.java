package io.devflow.ai.internal.outcome;

import io.devflow.ai.internal.security.AiActorProvider;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** A member reports what became of an AI answer. It calls no model. */
@RestController
@RequestMapping("/api/v1/ai/workspaces/{workspaceId}/answers/{answerId}")
public class AnswerOutcomeController {

    private final AnswerOutcomes outcomes;
    private final AiActorProvider actorProvider;

    public AnswerOutcomeController(AnswerOutcomes outcomes, AiActorProvider actorProvider) {
        this.outcomes = outcomes;
        this.actorProvider = actorProvider;
    }

    /** The value is checked by the service, so that every wrong or missing one has the same error code. */
    public record Report(String outcome) {
    }

    @PutMapping("/outcome")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void report(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("answerId") UUID answerId,
            @RequestBody(required = false) Report report) {
        outcomes.report(actorProvider.requireUserId(), workspaceId, answerId, report == null ? null : report.outcome());
    }
}
