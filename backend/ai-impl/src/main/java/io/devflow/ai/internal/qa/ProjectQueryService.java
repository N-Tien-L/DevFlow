package io.devflow.ai.internal.qa;

import io.devflow.ai.api.ChatTurn;
import io.devflow.ai.api.ProjectQueryAnswer;
import io.devflow.ai.api.ProjectQueryRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.llm.AiCallBudget;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.llm.DeterministicChatModel;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.LanguageDetector;
import io.devflow.ai.internal.security.PromptDefense;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import java.text.Normalizer;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Answers natural-language questions about a project from its board data only (T-033, T-082). A project id
 * is a workspace id (Board's {@code BoardApi} contract), so access is workspace membership.
 *
 * <p>Order of checks: authentication (401), input validation (400), per-user AI rate limit (429), workspace
 * membership (403); only then is board data read and the model called. {@link #answerVerifiedMember} skips
 * only the duplicate membership check for internal {@code ai-impl} callers (such as {@code ChatStreamService})
 * that already verified membership on the same turn. Questions, answers, and scratchpads are never logged.
 */
@Service
public class ProjectQueryService {

    static final int MAX_ANSWER_CHARS = 4000;

    private static final Logger log = LoggerFactory.getLogger(ProjectQueryService.class);
    // Control characters except tab and newline (CR dropped; CRLF becomes LF).
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private static final String DIAGNOSTIC_FENCED_JSON =
            "[HARD] format: Output contained markdown code fences or invalid JSON. "
                    + "Return ONLY raw RFC8259 JSON matching the required 6-field schema.";
    private static final String DIAGNOSTIC_INVALID_JSON =
            "[HARD] format: Output was empty or not valid RFC8259 JSON matching the required 6-field schema "
                    + "(no markdown fences or commentary).";
    private static final List<String> OMISSION_WORDS = List.of(
            "omitted", "not listed", "unlisted", "truncated",
            "b\u1ecf qua", "ch\u01b0a li\u1ec7t k\u00ea", "\u0111\u00e3 \u1ea9n", "\u1ea9n kh\u1ecfi");
    private static final List<String> LISTED_WORDS = List.of("listed", "li\u1ec7t k\u00ea");

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final BoardApi boardApi;
    private final AuthApi authApi;
    private final AiProperties properties;
    private final AiMetrics metrics;
    private final LogSanitizer logSanitizer;
    private final ProjectSnapshotBuilder snapshotBuilder;
    private final Clock clock;

    @Autowired
    public ProjectQueryService(AiChatGateway gateway, AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership, BoardApi boardApi, AuthApi authApi, AiProperties properties,
            AiMetrics metrics, LogSanitizer logSanitizer, ObjectProvider<Clock> clock) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.boardApi = boardApi;
        this.authApi = authApi;
        this.properties = properties;
        this.metrics = metrics;
        this.logSanitizer = logSanitizer;
        this.snapshotBuilder = new ProjectSnapshotBuilder(properties.getQa());
        this.clock = clock.getIfUnique(Clock::systemUTC);
    }

    public ProjectQueryAnswer answer(UUID userId, UUID projectId, String rawQuestion) {
        return answer(userId, projectId, rawQuestion, null);
    }

    /** @param timeZone IANA zone of the reader, or {@code null} for the configured default */
    public ProjectQueryAnswer answer(UUID userId, UUID projectId, String rawQuestion, String timeZone) {
        return executeAnswer(userId, projectId, rawQuestion, timeZone, List.of(), true);
    }

    /**
     * Internal {@code ai-impl} entry point for callers that already called
     * {@link WorkspaceMembershipChecker#requireMember} on this turn. Still enforces 401, 400, and 429.
     */
    public ProjectQueryAnswer answerVerifiedMember(UUID userId, UUID projectId, String rawQuestion) {
        return answerVerifiedMember(userId, projectId, rawQuestion, null, null);
    }

    /**
     * Same, for a chat question with the zone of its reader and the turns before it.
     *
     * @param history untrusted turns, oldest first, or {@code null}; used only to work out what the question refers to
     */
    public ProjectQueryAnswer answerVerifiedMember(UUID userId, UUID projectId, String rawQuestion, String timeZone,
            List<ChatTurn> history) {
        List<ChatTurn> turns = properties.getChat().isHistoryEnabled() ? PreviousTurns.newest(history) : List.of();
        metrics.recordChatHistory(turns.size());
        return executeAnswer(userId, projectId, rawQuestion, timeZone, turns, false);
    }

    private ProjectQueryAnswer executeAnswer(UUID userId, UUID projectId, String rawQuestion, String timeZone,
            List<ChatTurn> turns, boolean verifyMembership) {
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (projectId == null) {
            throw AiApiException.badRequest("PROJECT_REQUIRED", "projectId is required.");
        }
        String question = sanitize(rawQuestion);
        if (question.isEmpty()) {
            throw AiApiException.badRequest("AI_QUESTION_REQUIRED", "Question is required.");
        }
        if (question.length() > ProjectQueryRequest.MAX_QUESTION_LENGTH) {
            throw AiApiException.badRequest("AI_QUESTION_TOO_LONG", "Question must not exceed "
                    + ProjectQueryRequest.MAX_QUESTION_LENGTH + " characters.");
        }
        String protectedQuestion = PromptDefense.protectTrustedQuestion(question);
        if (protectedQuestion.isBlank()) {
            throw AiApiException.badRequest("AI_QUESTION_REQUIRED", "Question is required.");
        }
        ZoneId zone = ReaderTime.zone(timeZone, properties.getDefaultTimeZone());
        rateLimiter.check(userId, AiFeature.PROJECT_QA.tag());
        if (verifyMembership) {
            membership.requireMember(userId, projectId);
        }

        List<TaskSummary> tasks = loadTasks(projectId);
        AiProperties.Qa qa = properties.getQa();
        int maxPromptChars = properties.getChat().getMaxPromptChars();
        int formatOverhead = gateway.usesNativeStructuredOutput(GroundedQaResponse.class)
                ? 0
                : AiChatGateway.structuredFormatOverheadChars(GroundedQaResponse.class);
        String conversation = PreviousTurns.render(turns);
        String system = ProjectQueryPrompts.system(false, conversation);
        int attempts = Math.max(1, qa.getMaxOutputAttempts());
        int dataBudget = Math.max(0, maxPromptChars - system.length()
                - ProjectQueryPrompts.framingLength(conversation) - protectedQuestion.length() - formatOverhead
                - (attempts > 1 ? ProjectQueryPrompts.repairReserve(conversation) : 0));
        // A short follow-up names nothing to rank by, so the question before it counts as well.
        String rankingQuestion = turns.isEmpty() ? question
                : turns.get(turns.size() - 1).question() + "\n" + question;
        ProjectSnapshotBuilder.Built data = snapshotBuilder.build(
                tasks, this::displayName, userId, new ReaderTime(clock.instant(), zone), dataBudget, rankingQuestion);

        LanguageDetector.Language language = LanguageDetector.detect(
                PromptDefense.stripInvisibleAndControl(question));
        boolean strict = qa.getAbstentionMode() != AiProperties.Qa.AbstentionMode.BALANCED;
        Set<String> ctxTokens = ProjectQueryValidator.tokenizeContent(data.json());
        int tasksNotListed = Math.max(0, data.totalTasks() - data.tasksListed());

        String nextSystem = system;
        String nextUser = ProjectQueryPrompts.user(data.json(), protectedQuestion, conversation);

        for (int attempt = 1; attempt <= attempts; attempt++) {
            final boolean firstAttempt = attempt == 1;
            AtomicReference<List<String>> capturedErrors = new AtomicReference<>(List.of());
            AtomicReference<String> capturedAbstentionReason = new AtomicReference<>();
            AtomicReference<AiChatGateway.StructuredAttemptFailure> capturedFailure = new AtomicReference<>();
            try {
                AiStructuredCompletion<GroundedQaResponse> completion = gateway.completeEntity(
                        AiFeature.PROJECT_QA,
                        nextSystem,
                        nextUser,
                        GroundedQaResponse.class,
                        qa.getMaxOutputTokens(),
                        null,
                        candidate -> {
                            ProjectQueryValidator.ValidationResult result = ProjectQueryValidator.validate(
                                    candidate, data.validIds(), ctxTokens, language, strict, firstAttempt);
                            if (!result.valid()) {
                                capturedErrors.set(result.errors());
                                throw new AiMalformedOutputException(String.join("; ", result.codes()));
                            }
                            capturedAbstentionReason.set(result.abstentionReason());
                            return result.normalized();
                        },
                        capturedFailure::set);

                GroundedQaResponse normalized = completion.entity();
                String abstentionReason = capturedAbstentionReason.get();
                boolean abstained = abstentionReason != null || !Boolean.TRUE.equals(normalized.answerable());
                String finalAnswer = normalized.final_answer();

                if (abstained) {
                    metrics.recordQaAbstention(abstentionReason != null ? abstentionReason : "unanswerable");
                    finalAnswer = ProjectQueryPrompts.noInformation(language);
                } else if (strict && firstAttempt && !DeterministicChatModel.MODEL.equals(completion.model())) {
                    if (!verifyWithConditionalNli(userId, projectId, question, protectedQuestion,
                            conversation, normalized, data, qa, maxPromptChars)) {
                        abstained = true;
                        finalAnswer = ProjectQueryPrompts.noInformation(language);
                    }
                }

                if (!abstained && tasksNotListed > 0 && !ProjectQueryValidator.isExactNoInformation(finalAnswer)) {
                    finalAnswer = appendPartialSnapshotNote(finalAnswer, data.tasksListed(), tasksNotListed,
                            data.totalTasks(), language);
                }

                log.info("Project question answered userId={} projectId={} questionChars={} totalTasks={} "
                                + "tasksListed={} answerChars={} attempt={} model={} abstained={}",
                        userId, projectId, question.length(), data.totalTasks(), data.tasksListed(),
                        finalAnswer.length(), attempt, completion.model(), abstained);
                return new ProjectQueryAnswer(finalAnswer, data.totalTasks(), data.tasksListed());
            } catch (AiPromptRejectedException rejected) {
                if (firstAttempt) {
                    throw rejected;
                }
                log.warn("Project answer repair prompt rejected userId={} projectId={} attempt={}/{} code={}",
                        userId, projectId, attempt, attempts, rejected.getCode());
                break;
            } catch (AiMalformedOutputException malformed) {
                AiChatGateway.StructuredAttemptFailure failure = capturedFailure.get();
                log.warn("Project answer unusable userId={} projectId={} attempt={}/{} reason={}",
                        userId, projectId, attempt, attempts, malformed.getMessage());
                if (attempt < attempts) {
                    List<String> diagnostics = buildDiagnostics(capturedErrors.get(), failure);
                    String rawDraft = failure != null ? failure.rawText() : "";
                    String redactedDraft = logSanitizer.sanitize(PromptDefense.stripInvisibleAndControl(rawDraft));
                    String repairSystem = ProjectQueryPrompts.system(true, conversation);
                    int repairUserBudget = Math.max(0, maxPromptChars - repairSystem.length() - formatOverhead);
                    String candidateUser = ProjectQueryPrompts.repairUser(data.json(), protectedQuestion,
                            conversation, redactedDraft, diagnostics, data.validIds(), repairUserBudget);
                    long totalChars = (long) repairSystem.length() + candidateUser.length() + formatOverhead;
                    if (totalChars > maxPromptChars) {
                        log.warn("Project answer repair prompt exceeds budget; skipping retry userId={} projectId={} "
                                        + "attempt={}/{} promptChars={} maxPromptChars={}",
                                userId, projectId, attempt, attempts, totalChars, maxPromptChars);
                        break;
                    }
                    nextSystem = repairSystem;
                    nextUser = candidateUser;
                }
            }
        }
        metrics.recordQaAbstention("exhausted");
        throw AiApiException.outputInvalid();
    }

    /**
     * Runs conditional Pass-2 NLI when a fragility trigger matches in {@code STRICT} mode on attempt 1.
     * Returns {@code false} on explicit {@code supported == false} and when the request may not call the provider any
     * more; fails open otherwise.
     */
    private boolean verifyWithConditionalNli(UUID userId, UUID projectId, String question, String protectedQuestion,
            String conversation, GroundedQaResponse normalized, ProjectSnapshotBuilder.Built data, AiProperties.Qa qa,
            int maxPromptChars) {
        String trigger = ProjectQueryValidator.detectNliTrigger(
                question, normalized, data.citedEntrySummaries(), data.json());
        if (trigger == null) {
            return true;
        }
        if (AiCallBudget.spent()) {
            // An earlier try of this request took the call that the check needs. Nobody may read an answer that the
            // check was meant to stop, so say that there is no information.
            metrics.recordQaNliCheck("no_call_left");
            metrics.recordQaAbstention("nli_not_run");
            log.info("Project QA NLI had no provider call left; abstaining userId={} projectId={} trigger={}",
                    userId, projectId, trigger);
            return false;
        }
        String citedBlob = buildCitedBlob(normalized.citedTaskIds(), data.citedEntrySummaries(),
                normalized.evidence_quote());
        String nliSystem = ProjectQueryPrompts.nliSystem(conversation);
        String nliUser = ProjectQueryPrompts.nliUser(
                protectedQuestion, conversation, normalized.final_answer(), normalized.evidence_quote(), citedBlob);
        int nliOverhead = gateway.usesNativeStructuredOutput(NliVerificationResponse.class)
                ? 0
                : AiChatGateway.structuredFormatOverheadChars(NliVerificationResponse.class);
        long totalChars = (long) nliSystem.length() + nliUser.length() + nliOverhead;
        if (totalChars > maxPromptChars) {
            metrics.recordQaNliCheck("fail_open");
            log.warn("Project QA NLI skipped: prompt exceeds budget userId={} projectId={} trigger={} "
                            + "promptChars={} maxPromptChars={}",
                    userId, projectId, trigger, totalChars, maxPromptChars);
            return true;
        }
        try {
            AiStructuredCompletion<NliVerificationResponse> completion = gateway.completeEntity(
                    AiFeature.PROJECT_QA,
                    nliSystem,
                    nliUser,
                    NliVerificationResponse.class,
                    qa.getNliMaxTokens(),
                    0.0,
                    verdict -> verdict,
                    null);
            NliVerificationResponse verdict = completion == null ? null : completion.entity();
            if (verdict == null || verdict.supported() == null) {
                metrics.recordQaNliCheck("fail_open");
                log.warn("Project QA NLI returned null verdict; failing open userId={} projectId={} trigger={}",
                        userId, projectId, trigger);
                return true;
            }
            if (Boolean.FALSE.equals(verdict.supported())) {
                metrics.recordQaNliCheck("rejected");
                metrics.recordQaAbstention("nli_rejected");
                log.info("Project QA NLI rejected answer userId={} projectId={} trigger={}",
                        userId, projectId, trigger);
                return false;
            }
            metrics.recordQaNliCheck("supported");
            return true;
        } catch (RuntimeException failure) {
            metrics.recordQaNliCheck("fail_open");
            log.warn("Project QA NLI failed; failing open userId={} projectId={} trigger={} exceptionType={}",
                    userId, projectId, trigger, failure.getClass().getSimpleName());
            return true;
        }
    }

    private static String buildCitedBlob(List<String> citedIds, Map<String, String> entrySummaries, String quote) {
        if (citedIds != null && entrySummaries != null) {
            StringBuilder sb = new StringBuilder();
            String summaryEntry = null;
            for (String cid : citedIds) {
                String summary = entrySummaries.get(cid);
                if (summary == null || summary.isEmpty()) {
                    continue;
                }
                if (ProjectSnapshotBuilder.SUMMARY_ID.equals(cid)) {
                    if (summaryEntry == null) {
                        summaryEntry = summary;
                    }
                    continue;
                }
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(summary);
            }
            if (summaryEntry != null) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(summaryEntry);
            }
            if (!sb.isEmpty()) {
                return sb.toString();
            }
        }
        return Objects.requireNonNullElse(quote, "");
    }

    private static String appendPartialSnapshotNote(String answer, int tasksListed, int tasksNotListed, int totalTasks,
            LanguageDetector.Language language) {
        if (alreadyMentionsPartial(answer, tasksListed, tasksNotListed)) {
            return answer;
        }
        String note = language == LanguageDetector.Language.VI
                ? "\nL\u01b0u \u00fd: " + tasksNotListed + "/" + totalTasks
                        + " task \u0111\u00e3 \u0111\u01b0\u1ee3c \u1ea9n kh\u1ecfi danh s\u00e1ch chi ti\u1ebft "
                        + "do gi\u1edbi h\u1ea1n ng\u1eef c\u1ea3nh (" + tasksListed
                        + " \u0111\u01b0\u1ee3c li\u1ec7t k\u00ea); s\u1ed1 li\u1ec7u t\u1ed5ng h\u1ee3p v\u1eabn "
                        + "t\u00ednh to\u00e0n b\u1ed9 task."
                : "\nNote: " + tasksNotListed + " of " + totalTasks
                        + " tasks were omitted from the detailed list due to context limits (" + tasksListed
                        + " listed); summary counts cover all tasks.";
        if (answer.length() + note.length() <= MAX_ANSWER_CHARS) {
            return answer + note;
        }
        int allowed = Math.max(0, MAX_ANSWER_CHARS - note.length() - 1);
        return AiTextSanitizer.truncate(answer, allowed).stripTrailing() + "\u2026" + note;
    }

    private static boolean alreadyMentionsPartial(String answer, int tasksListed, int tasksNotListed) {
        if (!containsWholeNumber(answer, tasksNotListed)) {
            return false;
        }
        String lower = Normalizer.normalize(answer, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        for (String word : OMISSION_WORDS) {
            if (lower.contains(word)) {
                return true;
            }
        }
        if (containsWholeNumber(answer, tasksListed)) {
            for (String word : LISTED_WORDS) {
                if (lower.contains(word)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsWholeNumber(String text, int value) {
        String needle = Integer.toString(value);
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            boolean leftOk = from == 0 || !Character.isDigit(text.charAt(from - 1));
            int after = from + needle.length();
            boolean rightOk = after == text.length() || !Character.isDigit(text.charAt(after));
            if (leftOk && rightOk) {
                return true;
            }
            from = after;
        }
        return false;
    }

    private static List<String> buildDiagnostics(List<String> validatorErrors,
            AiChatGateway.StructuredAttemptFailure failure) {
        if (validatorErrors != null && !validatorErrors.isEmpty()) {
            return validatorErrors;
        }
        if (failure != null && failure.rawText().contains("```")) {
            return List.of(DIAGNOSTIC_FENCED_JSON);
        }
        return List.of(DIAGNOSTIC_INVALID_JSON);
    }

    private List<TaskSummary> loadTasks(UUID projectId) {
        try {
            return Objects.requireNonNullElse(boardApi.findTasksByProject(projectId), List.of());
        } catch (RuntimeException failure) {
            log.error("Project tasks could not be loaded projectId={} exceptionType={}",
                    projectId, failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }

    /** Display name only: e-mail addresses never reach the model. */
    private String displayName(UUID userId) {
        try {
            return authApi.findUser(userId).map(UserSummary::displayName).orElse(null);
        } catch (RuntimeException failure) {
            log.warn("Assignee name lookup failed exceptionType={}", failure.getClass().getSimpleName());
            return null;
        }
    }

    static String normalizeAnswer(String answer) {
        String cleaned = CONTROL.matcher(answer).replaceAll("").strip();
        if (cleaned.isEmpty() || cleaned.length() > MAX_ANSWER_CHARS) {
            throw new AiMalformedOutputException("answer length outside 1-" + MAX_ANSWER_CHARS);
        }
        return cleaned;
    }

    private static String sanitize(String question) {
        return CONTROL.matcher(Objects.requireNonNullElse(question, "")).replaceAll("").strip();
    }
}
