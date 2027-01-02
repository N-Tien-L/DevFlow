package io.devflow.ai.internal.outcome;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.api.AssistantActionResponse;
import io.devflow.ai.api.SuggestedFix;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Leaves {@code answerId} out of an answer that has none, so that answers are as before while the record is off.
 * Spring Boot registers it with the object mapper. {@code ai-api} has no Jackson, so the annotation is mixed in here.
 */
@Component
public class AnswerIdJson extends SimpleModule {

    public AnswerIdJson() {
        super("devflow-answer-id");
        setMixInAnnotation(SuggestedFix.class, WithoutNull.class);
        setMixInAnnotation(AiChecklistProposal.class, WithoutNull.class);
        setMixInAnnotation(AssistantActionResponse.class, WithoutNull.class);
    }

    private interface WithoutNull {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        UUID answerId();
    }
}
