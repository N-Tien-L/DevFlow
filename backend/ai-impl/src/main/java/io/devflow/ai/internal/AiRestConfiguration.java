package io.devflow.ai.internal;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.internal.analysis.CiAnalysisController;
import io.devflow.ai.internal.analysis.CiAnalysisService;
import io.devflow.ai.internal.analysis.CiAnalysisSettingsService;
import io.devflow.ai.internal.ask.DeadlineRiskController;
import io.devflow.ai.internal.ask.DeadlineRiskService;
import io.devflow.ai.internal.ask.ProjectAskController;
import io.devflow.ai.internal.ask.ProjectAskService;
import io.devflow.ai.internal.ask.RiskLabels;
import io.devflow.ai.internal.assistant.AssistantController;
import io.devflow.ai.internal.assistant.AssistantService;
import io.devflow.ai.internal.assistant.TaskAiContextLoader;
import io.devflow.ai.internal.breakdown.TaskBreakdownController;
import io.devflow.ai.internal.breakdown.TaskBreakdownService;
import io.devflow.ai.internal.ci.StoredCiSummaries;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.draft.BoardDraftController;
import io.devflow.ai.internal.draft.BoardDraftService;
import io.devflow.ai.internal.exception.AiApiControllerAdvice;
import io.devflow.ai.internal.exception.AiExceptionHandler;
import io.devflow.ai.internal.fix.AiChecklistController;
import io.devflow.ai.internal.fix.AiChecklistService;
import io.devflow.ai.internal.fix.SuggestedFixController;
import io.devflow.ai.internal.fix.SuggestedFixService;
import io.devflow.ai.internal.llm.AiChatClientConfig;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.outcome.AnswerIdJson;
import io.devflow.ai.internal.outcome.AnswerOutcomeController;
import io.devflow.ai.internal.plan.PlanController;
import io.devflow.ai.internal.plan.PlanService;
import io.devflow.ai.internal.qa.ProjectQueryController;
import io.devflow.ai.internal.qa.ProjectQueryService;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.summary.TaskSummaryController;
import io.devflow.ai.internal.summary.TaskSummaryService;
import io.devflow.ai.internal.taskhelp.SavedTaskSummaryService;
import io.devflow.ai.internal.taskhelp.TaskBlockersService;
import io.devflow.ai.internal.taskhelp.TaskHelpCalls;
import io.devflow.ai.internal.taskhelp.TaskHelpController;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.gitci.api.GitCiApi;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/**
 * Assembly for split REST: the two proposals, project questions, the three task features and chat. The monolith continues
 * to discover its own beans, so this class carries no stereotype. The owner supplies the other modules' APIs, the
 * stored CI summaries, the store of the shared task summaries and the record of answers.
 */
@EnableConfigurationProperties
// The offline responders and AskModel are package-private, so they are found by name.
@ComponentScan(basePackages = "io.devflow.ai.internal", useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = ".*\\.Deterministic(BoardDraft|TaskBreakdown|ProjectQuery|TaskSummary|SuggestedFix|CiDiagnosis|AiChecklist|"
                + "Assistant|Plan)Responder|.*\\.ask\\.AskModel"))
@Import({AiProperties.class, AiChatClientConfig.class, AiChatGateway.class, AiMetrics.class, AiRateLimiter.class,
        AiActorProvider.class, WorkspaceMembershipChecker.class, LogSanitizer.class,
        BoardDraftController.class, BoardDraftService.class,
        TaskBreakdownController.class, TaskBreakdownService.class,
        ProjectQueryController.class, ProjectQueryService.class, TaskSummaryController.class, TaskSummaryService.class,
        SuggestedFixController.class, SuggestedFixService.class, AiChecklistController.class, AiChecklistService.class,
        AiFeaturesController.class, ProjectAskController.class, ProjectAskService.class,
        RiskLabels.class, DeadlineRiskRules.class, DeadlineRiskController.class, DeadlineRiskService.class,
        PlanController.class, PlanService.class,
        TaskHelpController.class, TaskHelpCalls.class, TaskBlockersService.class, SavedTaskSummaryService.class,
        AnswerOutcomeController.class, AnswerIdJson.class,
        CiAnalysisService.class, CiAnalysisSettingsService.class, CiAnalysisController.class,
        AssistantService.class, AssistantController.class, TaskAiContextLoader.class,
        AiApiControllerAdvice.class, AiExceptionHandler.class})
public class AiRestConfiguration {

    @Bean
    TaskCiSummaryResolver taskCiSummaryResolver(GitCiApi gitCi, StoredCiSummaries summaries,
            WorkspaceMembershipChecker membership) {
        return new TaskCiSummaryResolver(gitCi, summaries, membership);
    }

    /** Chat has no STOMP broker here. The owner calls it and carries the frames to the gateway. */
    @Bean
    ChatStreamService chatStreamService(WorkspaceMembershipChecker membership, TaskBreakdownService breakdown,
            ProjectQueryService projectQuery, AiProperties properties, AssistantService assistant) {
        return new ChatStreamService(membership, breakdown, projectQuery, properties, assistant);
    }

    /** Only the parts with a REST route have a caller here, so the other parts of the service are absent. */
    @Bean
    AiServiceApi aiProposals(TaskBreakdownService breakdown, ProjectQueryService projectQuery,
            SuggestedFixService suggestedFix, AiChecklistService checklist, TaskSummaryService summary,
            BoardDraftService boardDraft) {
        return new AiService(null, breakdown, projectQuery, null, null, null, suggestedFix, checklist, summary,
                boardDraft, null, null);
    }
}
