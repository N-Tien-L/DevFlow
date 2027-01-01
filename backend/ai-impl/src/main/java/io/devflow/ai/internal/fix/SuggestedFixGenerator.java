package io.devflow.ai.internal.fix;

import io.devflow.ai.api.CiAnalysisResponse.Analysis;
import io.devflow.ai.api.SuggestedFixConfidence;
import io.devflow.ai.internal.analysis.CiAnalysisSources.TaskText;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.gitci.api.CiFailureEvidence;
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

    /** @param model null only when the provider did not name it */
    public record Diagnosis(Analysis analysis, String model) {}

    /**
     * Analyses a failed run from its evidence. Code checks the answer and sets the level (ci-failure-levels).
     *
     * @param task may be null when the task cannot be read
     * @throws AiApiException 502 when no attempt gives an answer of the right shape
     */
    public Diagnosis diagnose(String language, TaskText task, CiFailureEvidence evidence) {
        String system = CiDiagnosisPrompts.system(language);
        int room = properties.getChat().getMaxPromptChars() - system.length()
                - AiChatGateway.structuredFormatOverheadChars(CiDiagnosisDraft.class);
        CiDiagnosisPrompts.Prompt prompt = CiDiagnosisPrompts.user(task, evidence, room);
        int attempts = properties.getSuggestedFix().getMaxOutputAttempts();
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                var completion = gateway.completeEntity(AiFeature.SUGGESTED_FIX, system, prompt.user(),
                        CiDiagnosisDraft.class, properties.getSuggestedFix().getMaxOutputTokens(),
                        CiDiagnosisCheck::normalize);
                return new Diagnosis(CiDiagnosisCheck.decide(completion.entity(), evidence, prompt, language),
                        completion.model());
            } catch (AiMalformedOutputException malformed) {
                log.warn("CI diagnosis answer unusable attempt={}/{} reason={}", attempt, attempts,
                        malformed.getMessage());
            }
        }
        throw AiApiException.outputInvalid();
    }

    /** The result for a run about which the log says nothing. No model is asked. */
    public static Analysis withoutEvidence(String language) {
        return CiDiagnosisCheck.withoutEvidence(language);
    }
}
