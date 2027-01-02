package io.devflow.ai.internal;

import io.devflow.ai.api.AiChecklistProposal;
import io.devflow.ai.api.AiChecklistRequest;
import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.api.BoardDraftRequest;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.api.EmbeddingResult;
import io.devflow.ai.api.CiFailureSummary;
import io.devflow.ai.api.MyTasks;
import io.devflow.ai.api.ProjectQueryAnswer;
import io.devflow.ai.api.SuggestedFix;
import io.devflow.ai.api.SuggestedFixRequest;
import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.api.TaskCiFailure;
import io.devflow.ai.api.TaskDetails;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.api.TaskSummaryRequest;
import io.devflow.ai.internal.ask.ProjectAskService;
import io.devflow.ai.internal.breakdown.TaskBreakdownService;
import io.devflow.ai.internal.ci.CiFailureSummarizerService;
import io.devflow.ai.internal.ci.CiSummaryLookupService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.draft.BoardDraftService;
import io.devflow.ai.internal.fix.AiChecklistService;
import io.devflow.ai.internal.fix.SuggestedFixService;
import io.devflow.ai.internal.qa.ProjectQueryService;
import io.devflow.ai.internal.summary.TaskSummaryService;
import io.devflow.ai.internal.tasks.MyTasksService;
import io.devflow.ai.internal.tasks.TaskDetailsService;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The single shared AI brain (ARCHITECTURE.md Section 3): task breakdown, conversational
 * Q&amp;A, and CI/CD failure summarization. Task breakdown (T-032) lives in
 * {@link TaskBreakdownService}: a proposal only, never written to the board. Project Q&amp;A (T-033) lives in
 * {@link ProjectQueryService}: membership first, then answers grounded in Board data read through
 * {@code BoardApi} (never Board's internals — Section 10). CI failure summarization (T-031) lives in
 * {@link CiFailureSummarizerService}: redacts secrets, summarizes to 3 bullets under 100 words, and publishes
 * {@code CiFailureSummarizedEvent}; stored summaries are read back per workspace by {@link CiSummaryLookupService}
 * (T-035), and "what am I working on" by {@link MyTasksService} (T-035). Consumed by the chat WebSocket gateway ({@link ChatGatewayController})
 * and the MCP server ({@link McpToolConfig}) — both are thin adapters and must contain no AI logic of their own.
 */
@Service
public class AiService implements AiServiceApi {

    private final TaskBreakdownService taskBreakdownService;
    private final ProjectQueryService projectQueryService;
    private final CiSummaryLookupService ciSummaryLookupService;
    private final MyTasksService myTasksService;
    private final TaskCiSummaryResolver taskCiSummaryResolver;
    private final SuggestedFixService suggestedFixService;
    private final AiChecklistService aiChecklistService;
    private final TaskSummaryService taskSummaryService;
    private final BoardDraftService boardDraftService;
    private final ProjectAskService projectAskService;
    private final TaskDetailsService taskDetailsService;

    private final CiEmbeddingClient embeddings;

    @Override
    public EmbeddingResult embed(EmbeddingInput input) {
        return embeddings.embed(input);
    }

    public AiService(
            CiEmbeddingClient embeddings,
            TaskBreakdownService taskBreakdownService,
            ProjectQueryService projectQueryService,
            CiSummaryLookupService ciSummaryLookupService,
            MyTasksService myTasksService,
            TaskCiSummaryResolver taskCiSummaryResolver,
            SuggestedFixService suggestedFixService,
            AiChecklistService aiChecklistService,
            TaskSummaryService taskSummaryService,
            BoardDraftService boardDraftService,
            ProjectAskService projectAskService,
            TaskDetailsService taskDetailsService) {
        this.taskBreakdownService = taskBreakdownService;
        this.projectQueryService = projectQueryService;
        this.ciSummaryLookupService = ciSummaryLookupService;
        this.myTasksService = myTasksService;
        this.taskCiSummaryResolver = taskCiSummaryResolver;
        this.suggestedFixService = suggestedFixService;
        this.aiChecklistService = aiChecklistService;
        this.taskSummaryService = taskSummaryService;
        this.boardDraftService = boardDraftService;
        this.embeddings = embeddings;
        this.projectAskService = projectAskService;
        this.taskDetailsService = taskDetailsService;
    }

    @Override
    public ProjectQueryAnswer answerProjectQuery(UUID userId, UUID projectId, String question, String timeZone) {
        return projectQueryService.answer(userId, projectId, question, timeZone);
    }

    @Override
    public String answerAgentQuestion(UUID userId, UUID projectId, String question, String timeZone) {
        return projectAskService.answerByRules(userId, projectId, question, timeZone)
                .orElseGet(() -> projectQueryService.answer(userId, projectId, question, timeZone).answer());
    }

    @Override
    public TaskDetails getTask(UUID userId, UUID workspaceId, String task) {
        return taskDetailsService.get(userId, workspaceId, task);
    }

    @Override
    public TaskBreakdownProposal proposeTaskBreakdown(UUID userId, UUID workspaceId, String description) {
        return taskBreakdownService.propose(userId, workspaceId, description);
    }

    @Override
    public CiFailureSummary lookupCiFailureSummary(UUID userId, UUID workspaceId, String pipelineId) {
        return ciSummaryLookupService.lookup(userId, workspaceId, pipelineId);
    }

    @Override
    public MyTasks getMyTasks(UUID userId, UUID workspaceId) {
        return myTasksService.list(userId, workspaceId);
    }

    @Override
    public TaskCiFailure lookupTaskCiFailure(UUID userId, UUID workspaceId, UUID taskId) {
        return taskCiSummaryResolver.lookupLatestForMcp(userId, workspaceId, taskId);
    }

    @Override
    public SuggestedFix suggestedFix(UUID userId, UUID taskId, SuggestedFixRequest request) {
        return suggestedFixService.suggest(userId, taskId, request);
    }

    @Override
    public AiChecklistProposal proposeChecklist(UUID userId, UUID taskId, AiChecklistRequest request) {
        return aiChecklistService.propose(userId, taskId, request);
    }

    @Override
    public TaskSummaryProposal summarizeTask(UUID userId, UUID taskId, TaskSummaryRequest request) {
        return taskSummaryService.summarize(userId, taskId, request);
    }

    @Override
    public BoardDraftProposal proposeBoardDraft(UUID userId, BoardDraftRequest request) {
        return boardDraftService.propose(userId, request);
    }
}
