package io.devflow.ai.internal.assistant;

import io.devflow.ai.api.AiChecklistRequest;
import io.devflow.ai.api.AssistantActionRequest;
import io.devflow.ai.api.AssistantActionResponse;
import io.devflow.ai.api.ChatTurn;
import io.devflow.ai.api.TaskSummaryProposal;
import io.devflow.ai.internal.analysis.CiAnalysisService;
import io.devflow.ai.internal.assistant.TaskAiContextLoader.TaskAiContext;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.fix.AiChecklistService;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.qa.PreviousTurns;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.summary.TaskSummaryService;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * The actions of the assistant on a task, and its free questions about one. Nothing is stored or written: every answer
 * is a proposal that a person may confirm through the owning module.
 */
@Service
public class AssistantService {

    private static final int MAX_OUTPUT_TOKENS = 1024;
    private static final int ATTEMPTS = 2;
    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final BoardApi boardApi;
    private final TaskAiContextLoader contexts;
    private final CiAnalysisService analyses;
    private final AiChecklistService checklists;
    private final TaskSummaryService summaries;
    private final AiProperties properties;
    private final ObjectProvider<MeterRegistry> meters;
    private final SimpleMeterRegistry fallback = new SimpleMeterRegistry();

    AssistantService(AiChatGateway gateway, AiRateLimiter rateLimiter, WorkspaceMembershipChecker membership,
            BoardApi boardApi, TaskAiContextLoader contexts, CiAnalysisService analyses,
            AiChecklistService checklists, TaskSummaryService summaries, AiProperties properties,
            ObjectProvider<MeterRegistry> meters) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.boardApi = boardApi;
        this.contexts = contexts;
        this.analyses = analyses;
        this.checklists = checklists;
        this.summaries = summaries;
        this.properties = properties;
        this.meters = meters;
    }

    public AssistantActionResponse act(UUID userId, UUID taskId, AssistantActionRequest request) {
        AssistantAction action = action(request);
        String result = "error";
        try {
            AssistantActionResponse response = run(userId, taskId, action, request);
            result = "success";
            return response;
        } catch (AiApiException failure) {
            result = "AI_RATE_LIMITED".equals(failure.code()) ? "rate_limited" : "refused";
            throw failure;
        } catch (AiProviderUnavailableException unavailable) {
            result = "provider_unavailable";
            throw unavailable;
        } finally {
            count(action.name().toLowerCase(Locale.ROOT), result);
        }
    }

    private AssistantAction action(AssistantActionRequest request) {
        for (AssistantAction action : AssistantAction.values()) {
            if (request != null && action.name().equals(request.action())) {
                return action;
            }
        }
        count("unknown", "invalid_action");
        throw AiApiException.badRequest("AI_ACTION_INVALID", "This action does not exist.");
    }

    private AssistantActionResponse run(UUID userId, UUID taskId, AssistantAction action,
            AssistantActionRequest request) {
        if (action == AssistantAction.CREATE_CHECKLIST) {
            // Runs its own checks and takes its own unit of the personal limit.
            var proposal = checklists.propose(userId, taskId, new AiChecklistRequest(null, request.language()),
                    conversation(request.history(), request.revision()));
            return new AssistantActionResponse(action.name(), action.kind(), null, proposal.items(), null);
        }
        if (action == AssistantAction.SUMMARIZE_TASK) {
            var proposal = summaries.summarize(userId, taskId, null, conversation(request.history(), request.revision()));
            return new AssistantActionResponse(action.name(), action.kind(),
                    render(proposal, request.language()), null, null);
        }
        rateLimiter.check(userId, "assistant_action");
        UUID workspaceId = taskContext(taskId)
                .orElseThrow(() -> AiApiException.notFound("TASK_NOT_FOUND", "No task with this id exists."))
                .workspaceId();
        membership.requireMember(userId, workspaceId);
        TaskAiContext context = contexts.load(workspaceId, taskId);
        if ((action == AssistantAction.EXPLAIN_MORE || action == AssistantAction.DRAFT_FIX) && !context.hasFailure()) {
            throw context.ciUnavailable()
                    ? AiApiException.serviceUnavailable("CI_DATA_UNAVAILABLE",
                            "The CI failure data for this task could not be loaded. Please try again later.")
                    : AiApiException.notFound("CI_SUMMARY_NOT_FOUND", "No summarized CI failure is linked to this task.");
        }
        String language = request.language() != null ? request.language() : analyses.language(workspaceId);
        String system = AssistantPrompts.system(action.kind(), action.instruction(), language);
        String user = AssistantPrompts.user(context.data(), conversation(request.history(), request.revision()), null);
        log.info("Assistant action userId={} workspaceId={} taskId={} action={}", userId, workspaceId, taskId, action);
        if ("FIX".equals(action.kind())) {
            AssistantFixDraft fix = ask(system, user, AssistantFixDraft.class, AssistantValidator::fix);
            return new AssistantActionResponse(action.name(), action.kind(), null, null,
                    new AssistantActionResponse.Fix(fix.sign(), fix.cause(), fix.summary(), fix.reference()));
        }
        int limit = "COMMENT".equals(action.kind()) ? AssistantValidator.MAX_COMMENT : AssistantValidator.MAX_TEXT;
        String answer = askText(system, user, limit);
        // Comments are shown without Markdown.
        return new AssistantActionResponse(action.name(), action.kind(),
                "COMMENT".equals(action.kind()) ? AiTextSanitizer.withoutCodeMarks(answer) : answer, null, null);
    }

    /** Refuses a task that is not one of the workspace, without telling whether it exists. */
    public void requireTaskOf(UUID workspaceId, UUID taskId) {
        if (!taskContext(taskId).map(task -> workspaceId.equals(task.workspaceId())).orElse(false)) {
            throw AiApiException.forbidden();
        }
    }

    /**
     * One free question about a task, after the caller was found to belong to the workspace and
     * {@link #requireTaskOf} passed.
     */
    public String discuss(UUID userId, UUID workspaceId, UUID taskId, String question, String language,
            List<ChatTurn> history) {
        String result = "error";
        try {
            rateLimiter.check(userId, AiFeature.CHAT.tag());
            String asked = PromptDefense.protectTrustedQuestion(question);
            if (asked.isBlank()) {
                throw AiApiException.badRequest("AI_QUESTION_REQUIRED", "Question is required.");
            }
            TaskAiContext context = contexts.load(workspaceId, taskId);
            String system = AssistantPrompts.system("REPLY", "Answer the question of the developer about this task.",
                    language);
            String answer = askText(system,
                    AssistantPrompts.user(context.data(), conversation(history, null), asked),
                    AssistantValidator.MAX_TEXT);
            result = "success";
            return answer;
        } finally {
            count("discuss", result);
        }
    }

    private String conversation(List<ChatTurn> history, ChatTurn revision) {
        List<ChatTurn> kept = properties.getChat().isHistoryEnabled() ? PreviousTurns.newest(history) : List.of();
        return PreviousTurns.render(PreviousTurns.withRevision(kept, revision));
    }

    private <T> T ask(String system, String user, Class<T> type, UnaryOperator<T> validator) {
        return retried(() -> gateway
                .completeEntity(AiFeature.CHAT, system, user, type, MAX_OUTPUT_TOKENS, validator).entity());
    }

    /** Text needs no JSON around it: models that answer in plain words would be refused for a correct answer. */
    private String askText(String system, String user, int maxLength) {
        return retried(() -> gateway.completeText(AiFeature.CHAT, system, user, MAX_OUTPUT_TOKENS,
                answer -> AssistantValidator.text(answer, maxLength)).text());
    }

    private static <T> T retried(Supplier<T> call) {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                return call.get();
            } catch (AiMalformedOutputException malformed) {
                log.warn("Assistant answer unusable attempt={}/{} reason={}", attempt, ATTEMPTS,
                        malformed.getMessage());
            }
        }
        throw AiApiException.outputInvalid();
    }

    private Optional<TaskContext> taskContext(UUID taskId) {
        try {
            return boardApi.findTaskContext(taskId);
        } catch (RuntimeException failure) {
            log.error("Task context could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    private static String render(TaskSummaryProposal summary, String language) {
        boolean english = "en".equals(language);
        StringBuilder text = new StringBuilder(summary.overview());
        section(text, english ? "Decisions" : "Quyết định", summary.decisions());
        section(text, english ? "Open questions" : "Câu hỏi còn mở", summary.openQuestions());
        section(text, english ? "Next actions" : "Việc tiếp theo", summary.nextActions());
        return text.toString();
    }

    private static void section(StringBuilder text, String title, List<String> items) {
        if (items.isEmpty()) {
            return;
        }
        text.append("\n\n").append(title).append(':');
        for (String item : items) {
            text.append("\n- ").append(item);
        }
    }

    private void count(String action, String result) {
        meters.getIfAvailable(() -> fallback)
                .counter("devflow.ai.assistant_action", "action", action, "result", result).increment();
    }
}
