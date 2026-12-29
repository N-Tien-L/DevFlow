package io.devflow.ai.internal.breakdown;

import io.devflow.ai.api.TaskBreakdownProposal;
import io.devflow.ai.api.TaskBreakdownProposal.ProposedTask;
import io.devflow.ai.api.TaskBreakdownRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Proposes a 3-5 subtask breakdown of a requirement (T-032, T-081). Read-only toward the board: it returns
 * a proposal for the user to edit and never creates tasks or publishes task events.
 *
 * <p>Order of checks: authentication (401), input validation (400), per-user AI rate limit (429), workspace
 * membership (403), optional off-transaction read of existing workspace task titles via {@link BoardApi}
 * (fail-open, disabled by default), then the model. A malformed or invalid answer triggers targeted
 * validator-feedback repair retries up to {@code devflow.ai.breakdown.max-output-attempts} times in total
 * using {@code devflow.ai.breakdown.repair-temperature} and a secret-redacted, clipped prior draft, then
 * fails with 502.
 */
@Service
public class TaskBreakdownService {

    private static final Logger log = LoggerFactory.getLogger(TaskBreakdownService.class);
    // Control characters except tab and newline (CR dropped; CRLF becomes LF).
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    // ANSI OSC, CSI, and single-char ESC sequences (disjoint branches + possessive quantifiers: linear time).
    private static final Pattern ANSI_ESCAPE = Pattern.compile(
            "\u001B(?:\\][^\\u0007\\u001B]*+(?:\u0007|\u001B\\\\)|\\[[0-?]*+[ -/]*+[@-~]|[@-Z\\\\^-_])");
    private static final int UNICODE_TAG_MIN = 0xE0000;
    private static final int UNICODE_TAG_MAX = 0xE007F;
    private static final String DIAGNOSTIC_FENCED_JSON =
            "[HARD] format: Output contained markdown code fences or invalid JSON. "
                    + "Return ONLY raw RFC8259 JSON matching the required schema.";
    private static final String DIAGNOSTIC_INVALID_JSON =
            "[HARD] format: Output was not valid RFC8259 JSON matching the required schema "
                    + "(no markdown fences or commentary).";

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final AiProperties properties;
    private final LogSanitizer logSanitizer;
    private final AiMetrics metrics;
    private final ObjectProvider<BoardApi> boardApiProvider;

    @Autowired
    public TaskBreakdownService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            AiProperties properties,
            LogSanitizer logSanitizer,
            AiMetrics metrics,
            ObjectProvider<BoardApi> boardApiProvider) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.properties = properties;
        this.logSanitizer = logSanitizer;
        this.metrics = metrics;
        this.boardApiProvider = boardApiProvider;
    }

    public TaskBreakdownProposal propose(UUID userId, UUID workspaceId, String description) {
        return propose(userId, workspaceId, description, true);
    }

    /**
     * Internal entry point for callers that already verified workspace membership (e.g.
     * {@code ChatStreamService}). Still enforces authentication (401), input validation (400),
     * and the per-user AI rate limit (429); skips only the redundant membership check.
     */
    public TaskBreakdownProposal proposeVerifiedMember(UUID userId, UUID workspaceId, String description) {
        return propose(userId, workspaceId, description, false);
    }

    private TaskBreakdownProposal propose(
            UUID userId, UUID workspaceId, String description, boolean checkMembership) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (workspaceId == null) {
            throw AiApiException.badRequest("WORKSPACE_REQUIRED", "workspaceId is required.");
        }
        String requirement = sanitize(description);
        if (requirement.isEmpty()) {
            throw AiApiException.badRequest("AI_DESCRIPTION_REQUIRED", "Description is required.");
        }
        if (requirement.length() > TaskBreakdownRequest.MAX_DESCRIPTION_LENGTH) {
            throw AiApiException.badRequest("AI_DESCRIPTION_TOO_LONG", "Description must not exceed "
                    + TaskBreakdownRequest.MAX_DESCRIPTION_LENGTH + " characters.");
        }
        rateLimiter.check(userId, AiFeature.TASK_BREAKDOWN.tag());
        if (checkMembership) {
            membership.requireMember(userId, workspaceId);
        }

        AiProperties.Breakdown breakdown = properties.getBreakdown();
        int maxPromptChars = properties.getChat().getMaxPromptChars();
        int attempts = Math.max(1, breakdown.getMaxOutputAttempts());
        int maxOutputTokens = breakdown.getMaxOutputTokens();

        List<String> existingTitles = breakdown.isBacklogContextEnabled()
                ? loadExistingTaskTitles(workspaceId, breakdown.getBacklogContextMaxTasks())
                : List.of();

        int formatOverhead = gateway.usesNativeStructuredOutput(TaskBreakdownProposal.class)
                ? 0
                : AiChatGateway.structuredFormatOverheadChars(TaskBreakdownProposal.class);

        String nextSystem = TaskBreakdownPrompts.system(!existingTitles.isEmpty(), false);
        int initialUserBudget = Math.max(0, maxPromptChars - nextSystem.length() - formatOverhead);
        String nextUser = TaskBreakdownPrompts.user(
                requirement, existingTitles, breakdown.isFewShotEnabled(), initialUserBudget);
        String repairSystem = null;
        Double temperatureOverride = null;

        for (int attempt = 1; attempt <= attempts; attempt++) {
            AtomicReference<List<String>> capturedErrors = new AtomicReference<>(List.of());
            AtomicReference<AiChatGateway.StructuredAttemptFailure> capturedFailure = new AtomicReference<>();
            try {
                AiStructuredCompletion<TaskBreakdownProposal> completion = gateway.completeEntity(
                        AiFeature.TASK_BREAKDOWN,
                        nextSystem,
                        nextUser,
                        TaskBreakdownProposal.class,
                        maxOutputTokens,
                        temperatureOverride,
                        candidate -> {
                            TaskBreakdownValidator.ValidationResult result =
                                    TaskBreakdownValidator.validateWithDetails(candidate);
                            if (!result.valid()) {
                                capturedErrors.set(result.errors());
                                throw new AiMalformedOutputException(
                                        TaskBreakdownValidator.summarizeErrors(result.errors()));
                            }
                            return result.normalized();
                        },
                        capturedFailure::set);
                TaskBreakdownProposal proposal = stripEchoedDatamarkers(completion.entity());
                log.info("Task breakdown proposed userId={} workspaceId={} subtasks={} attempt={} model={}",
                        userId, workspaceId, proposal.subtasks().size(), attempt, completion.model());
                return proposal;
            } catch (AiPromptRejectedException rejected) {
                if (attempt == 1) {
                    throw rejected;
                }
                log.warn("Task breakdown repair prompt rejected by gateway userId={} workspaceId={} "
                                + "attempt={}/{} code={}",
                        userId, workspaceId, attempt, attempts, rejected.getCode());
                break;
            } catch (AiMalformedOutputException malformed) {
                AiChatGateway.StructuredAttemptFailure failure = capturedFailure.get();
                if (failure != null) {
                    metrics.recordBreakdownWastedTokens(failure.promptTokens(), failure.completionTokens());
                }
                String reason = (failure != null && failure.parseFailed()) ? "invalid_json" : "validation_failed";
                log.warn("Task breakdown answer unusable userId={} workspaceId={} attempt={}/{} reason={}",
                        userId, workspaceId, attempt, attempts, reason);
                if (attempt < attempts) {
                    List<String> diagnostics = buildDiagnostics(capturedErrors.get(), failure);
                    String redactedDraft = sanitizeDraft(
                            logSanitizer.sanitize(failure != null ? failure.rawText() : ""));
                    if (repairSystem == null) {
                        repairSystem = TaskBreakdownPrompts.system(false, true);
                    }
                    int repairUserBudget = Math.max(0, maxPromptChars - repairSystem.length() - formatOverhead);
                    String candidateUser = TaskBreakdownPrompts.repairUser(
                            requirement, redactedDraft, diagnostics, repairUserBudget);
                    long totalChars = (long) repairSystem.length() + candidateUser.length() + formatOverhead;
                    if (totalChars > maxPromptChars) {
                        log.warn("Task breakdown repair prompt exceeds budget; skipping retry userId={} "
                                        + "workspaceId={} attempt={}/{} promptChars={} maxPromptChars={}",
                                userId, workspaceId, attempt, attempts, totalChars, maxPromptChars);
                        break;
                    }
                    metrics.recordBreakdownRepairRetry(reason);
                    nextSystem = repairSystem;
                    nextUser = candidateUser;
                    temperatureOverride = breakdown.getRepairTemperature();
                }
            }
        }
        throw AiApiException.outputInvalid();
    }

    private List<String> loadExistingTaskTitles(UUID workspaceId, int maxTasks) {
        if (boardApiProvider == null || maxTasks <= 0) {
            return List.of();
        }
        BoardApi boardApi = boardApiProvider.getIfAvailable();
        if (boardApi == null) {
            return List.of();
        }
        try {
            List<TaskSummary> tasks = boardApi.findTasksByProject(workspaceId);
            if (tasks == null || tasks.isEmpty()) {
                return List.of();
            }
            List<String> titles = new ArrayList<>(Math.min(tasks.size(), maxTasks));
            for (TaskSummary task : tasks) {
                if (titles.size() >= maxTasks) {
                    break;
                }
                if (task == null) {
                    continue;
                }
                String cleaned = TaskBreakdownPrompts.sanitizeExistingTaskTitle(task.title());
                if (!cleaned.isEmpty()) {
                    titles.add(cleaned);
                }
            }
            return List.copyOf(titles);
        } catch (RuntimeException ex) {
            log.warn("Failed to load workspace backlog context workspaceId={} exceptionType={}",
                    workspaceId, ex.getClass().getSimpleName());
            return List.of();
        }
    }

    private static TaskBreakdownProposal stripEchoedDatamarkers(TaskBreakdownProposal proposal) {
        if (proposal == null || proposal.subtasks() == null) {
            return proposal;
        }
        List<ProposedTask> cleaned = proposal.subtasks().stream()
                .map(task -> task == null ? null : new ProposedTask(
                        PromptDefense.stripEchoedDatamarkers(task.title()),
                        PromptDefense.stripEchoedDatamarkers(task.description()),
                        task.checklist() == null ? null : task.checklist().stream()
                                .map(PromptDefense::stripEchoedDatamarkers)
                                .toList()))
                .toList();
        return new TaskBreakdownProposal(cleaned);
    }

    private static List<String> buildDiagnostics(
            List<String> validatorErrors, AiChatGateway.StructuredAttemptFailure failure) {
        if (validatorErrors != null && !validatorErrors.isEmpty()) {
            return validatorErrors;
        }
        if (failure != null && failure.rawText().contains("```")) {
            return List.of(DIAGNOSTIC_FENCED_JSON);
        }
        return List.of(DIAGNOSTIC_INVALID_JSON);
    }

    private static String sanitize(String description) {
        return CONTROL.matcher(Objects.requireNonNullElse(description, "")).replaceAll("").strip();
    }

    /**
     * Strips ANSI escapes, control chars (except {@code \n}/{@code \t}), {@code \p{Cf}} format/bidi chars,
     * and Unicode tag code points ({@code U+E0000..U+E007F}) from a secret-redacted draft without stripping
     * angle brackets or capping long tokens (which would corrupt compact JSON).
     */
    private static String sanitizeDraft(String redactedDraft) {
        if (redactedDraft == null || redactedDraft.isEmpty()) {
            return "";
        }
        String withoutAnsi = ANSI_ESCAPE.matcher(redactedDraft).replaceAll("");
        StringBuilder out = new StringBuilder(withoutAnsi.length());
        int i = 0;
        int len = withoutAnsi.length();
        while (i < len) {
            int cp = withoutAnsi.codePointAt(i);
            if (!isDisallowedDraftCodePoint(cp)) {
                out.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    private static boolean isDisallowedDraftCodePoint(int cp) {
        if (cp == '\n' || cp == '\t') {
            return false;
        }
        if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT) {
            return true;
        }
        return cp >= UNICODE_TAG_MIN && cp <= UNICODE_TAG_MAX;
    }
}
