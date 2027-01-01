package io.devflow.ai.internal.plan;

import io.devflow.ai.api.TaskPlan;
import io.devflow.ai.api.TaskPlanRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.board.api.TaskCommentThread;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Plans work: tasks that exist already come first and cost no AI turn, then the model proposes tasks or asks back. The
 * request is never logged or stored; the metric holds only what kind of answer it got.
 */
@Service
public class PlanService {
    private static final Logger log = LoggerFactory.getLogger(PlanService.class);
    /** Looking for similar tasks calls no model, so it has its own, wider limit. */
    private static final int LOOKUPS_PER_MINUTE = 60;
    private static final int MAX_SIMILAR = 5;

    private final BoardApi board;
    private final WorkspaceMembershipChecker membership;
    private final AiChatGateway gateway;
    private final AiRateLimiter aiLimit;
    private final AiRateLimiter lookupLimit;
    private final AiProperties properties;
    private final MeterRegistry meters;
    private final LogSanitizer secrets;

    public PlanService(BoardApi board, WorkspaceMembershipChecker membership, AiChatGateway gateway,
            AiRateLimiter aiLimit, AiProperties properties, ObjectProvider<MeterRegistry> meters,
            LogSanitizer secrets) {
        this.board = board;
        this.membership = membership;
        this.gateway = gateway;
        this.aiLimit = aiLimit;
        this.properties = properties;
        this.secrets = secrets;
        this.meters = meters.getIfAvailable(SimpleMeterRegistry::new);
        this.lookupLimit = new AiRateLimiter(LOOKUPS_PER_MINUTE, Duration.ofMinutes(1), this.meters);
    }

    public TaskPlan plan(UUID user, TaskPlanRequest request) {
        if (!properties.getPlanning().isEnabled()) {
            throw AiApiException.notFound("AI_FEATURE_DISABLED", "This feature is switched off.");
        }
        String text = PromptDefense.stripInvisibleAndControl(request.request()).strip();
        if (text.isEmpty()) {
            throw AiApiException.badRequest("AI_DESCRIPTION_REQUIRED", "Description is required.");
        }
        ProjectFacts facts = facts(user, request.workspaceId(), request.boardId());
        SplitTask split = request.taskId() == null ? null : splitTask(request.workspaceId(), request.taskId());
        List<ProjectFacts.Task> candidates = split == null ? facts.tasks()
                : facts.tasks().stream().filter(task -> !request.taskId().equals(task.id())).toList();
        var titles = new SimilarTitles(text, candidates);
        List<ProjectFacts.Task> similar = request.ignoreSimilar() ? List.of() : titles.similar(MAX_SIMILAR);
        TaskPlan plan = similar.isEmpty()
                ? withoutExisting(propose(user, request, text, titles, split), titles, facts,
                        request.ignoreSimilar()) : similar(similar, facts);
        plan = plan.withPartialSearch(facts.totalTasks() > facts.tasks().size());
        meters.counter("devflow.ai.plan", "kind", plan.kind().name()).increment();
        return plan;
    }

    /** Membership was checked before this read; a task of another workspace looks missing. */
    private SplitTask splitTask(UUID workspaceId, UUID taskId) {
        TaskCommentThread thread;
        try {
            thread = board.findTaskCommentThread(workspaceId, taskId, 1).orElse(null);
        } catch (RuntimeException failure) {
            log.error("Task could not be read for planning workspaceId={} taskId={} exceptionType={}", workspaceId,
                    taskId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        if (thread == null || !workspaceId.equals(thread.workspaceId())) {
            throw AiApiException.notFound("TASK_NOT_FOUND", "The task was not found.");
        }
        if (!thread.active()) {
            throw AiApiException.conflict("TASK_ARCHIVED", "This task is archived, so it cannot be split.");
        }
        List<String> checklist;
        try {
            checklist = board.findTaskChecklist(workspaceId, taskId);
        } catch (RuntimeException failure) {
            log.error("Task checklist could not be read for planning workspaceId={} taskId={} exceptionType={}",
                    workspaceId, taskId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        return new SplitTask(thread.title(), thread.description(), checklist);
    }

    /** Membership comes before everything else, so nobody learns whether a workspace or board exists. */
    private ProjectFacts facts(UUID user, UUID workspace, UUID boardId) {
        membership.requireMember(user, workspace);
        lookupLimit.check(user, "plan_lookup");
        ProjectFacts facts;
        try {
            facts = board.findProjectFacts(workspace);
        } catch (RuntimeException failure) {
            log.error("Project facts could not be loaded workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        if (boardId != null && facts.boards().stream().noneMatch(found -> found.id().equals(boardId))) {
            throw AiApiException.notFound("BOARD_NOT_FOUND", "The board was not found.");
        }
        return facts;
    }

    private TaskPlan propose(UUID user, TaskPlanRequest request, String text, SimilarTitles titles, SplitTask split) {
        List<TaskPlanRequest.Answer> answers = request.answers() == null ? List.of() : request.answers();
        // Nobody is asked twice.
        boolean mayAsk = answers.isEmpty();
        aiLimit.check(user, AiFeature.TASK_BREAKDOWN.tag());
        String system = PlanPrompts.system(mayAsk, request.language(), split != null);
        String prompt = PlanPrompts.user(secrets, text, answers, titles.closest(MAX_SIMILAR), split);
        String retry = "";
        int attempts = properties.getBreakdown().getMaxOutputAttempts();
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return gateway.completeEntity(AiFeature.TASK_BREAKDOWN, system, prompt + retry, PlanOutput.class,
                        properties.getBreakdown().getMaxOutputTokens(), answer -> {
                            answer.checked(mayAsk);
                            return answer;
                        }).entity().checked(mayAsk);
            } catch (AiMalformedOutputException unusable) {
                log.warn("Plan unusable workspaceId={} attempt={}/{} reason={}", request.workspaceId(), attempt,
                        attempts, unusable.getMessage());
                retry = "\n\nYour previous answer was refused: " + unusable.getMessage() + ". Answer again.";
            }
        }
        throw AiApiException.outputInvalid();
    }

    /**
     * Drops what the team already has to do. When that is everything, those tasks are the answer. Who has seen the
     * similar tasks and still wants a plan gets every proposal, because the same answer again would lead nowhere.
     */
    private static TaskPlan withoutExisting(TaskPlan plan, SimilarTitles titles, ProjectFacts facts,
            boolean keepExisting) {
        if (plan.kind() != TaskPlan.Kind.TASKS) return plan;
        Map<String, ProjectFacts.Task> open = titles.openByTitle();
        var seen = new HashSet<String>();
        var existing = new ArrayList<ProjectFacts.Task>();
        var fresh = new ArrayList<TaskPlan.Task>();
        for (TaskPlan.Task task : plan.tasks()) {
            String title = SimilarTitles.normal(task.title());
            if (!title.isEmpty() && !seen.add(title)) continue;
            if (!keepExisting && open.containsKey(title)) {
                existing.add(open.get(title));
            } else {
                fresh.add(task);
            }
        }
        return fresh.isEmpty() ? similar(existing.stream().limit(MAX_SIMILAR).toList(), facts)
                : new TaskPlan(TaskPlan.Kind.TASKS, List.of(), List.of(), List.copyOf(fresh), false);
    }

    private static TaskPlan similar(List<ProjectFacts.Task> tasks, ProjectFacts facts) {
        Map<UUID, String> boards = facts.boards().stream()
                .collect(Collectors.toMap(ProjectFacts.Board::id, ProjectFacts.Board::name));
        return new TaskPlan(TaskPlan.Kind.SIMILAR, tasks.stream().map(task -> new TaskPlan.Similar(task.id(),
                task.key(), task.title(), task.boardId(), boards.get(task.boardId()), task.status())).toList(),
                List.of(), List.of(), false);
    }
}
