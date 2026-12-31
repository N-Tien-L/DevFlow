package io.devflow.ai.internal.fix;

import io.devflow.ai.api.SuggestedFixConfidence;
import io.devflow.ai.internal.analysis.CiAnalysisSources.TaskText;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Asks the model for a remediation of one summarized failure: the same prompt, validation and attempts for the suggested
 * fix that a person asks for and for the stored analysis.
 */
public final class SuggestedFixGenerator {

    private static final Logger log = LoggerFactory.getLogger(SuggestedFixGenerator.class);

    private final AiChatGateway gateway;
    private final AiProperties properties;

    public SuggestedFixGenerator(AiChatGateway gateway, AiProperties properties) {
        this.gateway = gateway;
        this.properties = properties;
    }

    public record Generated(String summary, List<String> steps, String diff, SuggestedFixConfidence confidence,
            List<String> caveats, String model) {}

    /**
     * @param task may be null when the task cannot be read
     * @throws AiApiException 502 when no attempt gives a valid answer
     */
    public Generated generate(String language, TaskText task, String repo, String commitSha, String providerRunId,
            Integer runAttempt, String summaryMarkdown) {
        String userPrompt = SuggestedFixPrompts.user(
                task == null ? null : task.title(),
                task == null ? null : task.status(),
                repo, commitSha, providerRunId, runAttempt, summaryMarkdown);

        int attempts = properties.getSuggestedFix().getMaxOutputAttempts();
        for (int attemptNumber = 1; attemptNumber <= attempts; attemptNumber++) {
            try {
                AiStructuredCompletion<SuggestedFixDraft> completion = gateway.completeEntity(
                        AiFeature.SUGGESTED_FIX, SuggestedFixPrompts.system(language), userPrompt,
                        SuggestedFixDraft.class,
                        properties.getSuggestedFix().getMaxOutputTokens(), SuggestedFixValidator::normalize);
                SuggestedFixDraft draft = completion.entity();
                return new Generated(draft.summary(), draft.steps(), draft.diff(),
                        SuggestedFixConfidence.valueOf(draft.confidence()), draft.caveats(), completion.model());
            } catch (AiMalformedOutputException malformed) {
                log.warn("Suggested fix answer unusable attempt={}/{} reason={}", attemptNumber, attempts,
                        malformed.getMessage());
            }
        }
        throw AiApiException.outputInvalid();
    }
}
