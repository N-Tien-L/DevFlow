package io.devflow.ai.internal.taskhelp;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** What the routes about one task share: the checks before anything of the task is read, and the metric after. */
@Component
public class TaskHelpCalls {
    private static final Logger log = LoggerFactory.getLogger(TaskHelpCalls.class);
    /** These calls need no model, so they have their own, wider limit. */
    private static final int LOOKUPS_PER_MINUTE = 60;

    private final BoardApi board;
    private final WorkspaceMembershipChecker membership;
    private final AiProperties properties;
    private final MeterRegistry meters;
    private final AiRateLimiter lookupLimit;

    @Autowired
    TaskHelpCalls(BoardApi board, WorkspaceMembershipChecker membership, AiProperties properties,
            ObjectProvider<MeterRegistry> meters) {
        this(board, membership, properties, meters.getIfAvailable(SimpleMeterRegistry::new));
    }

    TaskHelpCalls(BoardApi board, WorkspaceMembershipChecker membership, AiProperties properties,
            MeterRegistry meters) {
        this.board = board;
        this.membership = membership;
        this.properties = properties;
        this.meters = meters;
        this.lookupLimit = new AiRateLimiter(LOOKUPS_PER_MINUTE, Duration.ofMinutes(1), meters);
    }

    /** @param result value of the metric tag */
    record Counted<T>(T answer, String result) {
    }

    /** @param work gets the workspace of the task, of which the caller is a member */
    <T> T run(String kind, UUID user, UUID taskId, Function<UUID, Counted<T>> work) {
        String result = "error";
        try {
            Counted<T> counted = work.apply(workspaceOf(user, taskId));
            result = counted.result();
            return counted.answer();
        } catch (AiApiException refused) {
            result = switch (refused.code()) {
                case "AI_RATE_LIMITED" -> "rate_limited";
                case "AI_SUMMARY_NO_INPUT" -> "no_input";
                case "AI_INVALID_RESPONSE" -> "invalid_output";
                default -> refused.status().is4xxClientError() ? "refused" : "error";
            };
            throw refused;
        } catch (AiProviderUnavailableException unavailable) {
            result = "provider_unavailable";
            throw unavailable;
        } finally {
            meters.counter("devflow.ai.task_help", "kind", kind, "result", result).increment();
        }
    }

    /** The same lookup limit for another route that tells whether a task exists before it uses the AI limit. */
    public void lookup(UUID user) {
        lookupLimit.check(user, "task_lookup");
    }

    /** An unknown task and a task of another workspace give the same answer. */
    private UUID workspaceOf(UUID user, UUID taskId) {
        if (!properties.getTaskHelp().isEnabled()) {
            throw AiApiException.notFound("AI_FEATURE_DISABLED", "This feature is switched off.");
        }
        TaskContext task;
        try {
            task = board.findTaskContext(taskId).orElse(null);
        } catch (RuntimeException failure) {
            log.error("Task context could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        if (task == null) {
            throw AiApiException.forbidden();
        }
        membership.requireMember(user, task.workspaceId());
        if (!task.active()) {
            throw AiApiException.conflict("TASK_ARCHIVED", "This task is archived.");
        }
        lookupLimit.check(user, "task_lookup");
        return task.workspaceId();
    }
}
