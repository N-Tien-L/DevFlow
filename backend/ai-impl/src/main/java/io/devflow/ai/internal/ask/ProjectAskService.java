package io.devflow.ai.internal.ask;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectAnswer.Ai;
import io.devflow.ai.api.ProjectAnswer.AiState;
import io.devflow.ai.api.ProjectAnswer.Kind;
import io.devflow.ai.api.ProjectExplanation;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.ai.api.ProjectHome;
import io.devflow.ai.api.ProjectQueryRequest;
import io.devflow.ai.api.ProjectQuestionRequest;
import io.devflow.ai.internal.ProjectQuestions;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.qa.ReaderTime;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.auth.api.AuthApi;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.ProjectFacts;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.ProjectGitFacts;
import io.devflow.gitci.api.TaskGitSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Answers project questions: rules first, the model only for a question they do not understand in full. The question
 * itself is never logged or stored; the metrics hold what kind of answer it got.
 */
@Service
public class ProjectAskService {
    private static final Logger log = LoggerFactory.getLogger(ProjectAskService.class);
    /** Lookups call no model, so they have their own, wider limit. */
    private static final int LOOKUPS_PER_MINUTE = 60;
    private static final String TOO_LARGE = "AI_PROJECT_TOO_LARGE";
    private static final Set<String> RULES_CANNOT_ANSWER =
            Set.of(TOO_LARGE, "PROJECT_DATA_UNAVAILABLE", "AI_RATE_LIMITED");

    private final BoardApi board;
    private final GitCiApi git;
    private final AuthApi auth;
    private final WorkspaceMembershipChecker membership;
    private final AskModel model;
    private final RiskLabels riskLabels;
    private final AiRateLimiter aiLimit;
    private final AiRateLimiter lookupLimit;
    private final AiProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;
    private final LogSanitizer secrets;

    @Autowired
    ProjectAskService(BoardApi board, GitCiApi git, AuthApi auth, WorkspaceMembershipChecker membership, AskModel model,
            RiskLabels riskLabels, AiRateLimiter aiLimit, AiProperties properties,
            ObjectProvider<MeterRegistry> meters) {
        this(board, git, auth, membership, model, riskLabels, aiLimit, properties,
                meters.getIfAvailable(SimpleMeterRegistry::new), Clock.systemUTC());
    }

    ProjectAskService(BoardApi board, GitCiApi git, AuthApi auth, WorkspaceMembershipChecker membership, AskModel model,
            RiskLabels riskLabels, AiRateLimiter aiLimit, AiProperties properties, MeterRegistry meters, Clock clock) {
        this.board = board;
        this.git = git;
        this.auth = auth;
        this.membership = membership;
        this.model = model;
        this.riskLabels = riskLabels;
        this.aiLimit = aiLimit;
        this.lookupLimit = new AiRateLimiter(LOOKUPS_PER_MINUTE, Duration.ofMinutes(1), meters);
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
        this.secrets = new LogSanitizer(properties);
    }

    /** For a caller that wants the rules only: {@link #answerByRules} needs neither the model nor the AI budget. */
    public static ProjectAskService rulesOnly(BoardApi board, GitCiApi git, AuthApi auth,
            WorkspaceMembershipChecker membership, RiskLabels riskLabels, AiProperties properties,
            ObjectProvider<MeterRegistry> meters) {
        return new ProjectAskService(board, git, auth, membership, null, riskLabels, null, properties, meters);
    }

    /**
     * The answer of the rules as English text, for a coding agent. Empty when they do not understand all of the question,
     * when the panel is switched off, or when they cannot read the whole workspace: then the caller asks the model.
     */
    public Optional<String> answerByRules(UUID user, UUID workspace, String rawQuestion, String timeZone) {
        if (user == null) {
            throw AiApiException.authenticationRequired();
        }
        String question = AiTextSanitizer.sanitize(rawQuestion == null ? "" : rawQuestion);
        if (question.isEmpty()) {
            throw AiApiException.badRequest("AI_QUESTION_REQUIRED", "Question is required.");
        }
        if (rawQuestion.strip().length() > ProjectQueryRequest.MAX_QUESTION_LENGTH) {
            throw AiApiException.badRequest("AI_QUESTION_TOO_LONG", "Question must not exceed "
                    + ProjectQueryRequest.MAX_QUESTION_LENGTH + " characters.");
        }
        Optional<String> answer = properties.getProjectAsk().isEnabled()
                ? rulesText(user, workspace, question, timeZone) : Optional.empty();
        meters.counter("devflow.ai.mcp_query", "path", answer.isPresent() ? "rules" : "model").increment();
        return answer;
    }

    private Optional<String> rulesText(UUID user, UUID workspace, String question, String timeZone) {
        AskFacts facts;
        try {
            facts = facts(user, workspace, null, timeZone);
        } catch (AiApiException refused) {
            // The earlier project Q&A reads the board in another way and has the limit of the AI budget.
            if (RULES_CANNOT_ANSWER.contains(refused.code())) {
                return Optional.empty();
            }
            throw refused;
        }
        Interpretation read = QuestionRules.interpret(question, null, facts);
        return read instanceof Interpretation.Unknown ? Optional.empty()
                : ProjectAnswerText.of(answer(read, facts, Ai.NOT_USED), facts.zone(), secrets);
    }

    public ProjectHome home(UUID user, UUID workspace, UUID boardId, String timeZone) {
        AskFacts facts = facts(user, workspace, boardId, timeZone);
        return ProjectDigest.home(facts, risks(facts));
    }

    /** Labels only when the risk-labels flag is on: off, the panel looks as it did before the change. */
    private List<RiskLabels.Labelled> risks(AskFacts facts) {
        return properties.getRiskLabels().isEnabled() ? riskLabels.labels(facts) : List.of();
    }

    public ProjectAnswer answer(UUID user, ProjectQuestionRequest request) {
        String question = AiTextSanitizer.sanitize(request.question() == null ? "" : request.question());
        if (request.filter() == null && question.isEmpty()) {
            throw AiApiException.badRequest("AI_QUESTION_REQUIRED", "Question is required.");
        }
        ProjectAnswer answer;
        var why = new AtomicReference<>(Interpretation.Why.NONE);
        if (request.filter() == null && ProjectQuestions.intent(question) == ProjectQuestions.Intent.GREETING) {
            answer = greeting(user, request.workspaceId());
        } else {
            AskFacts facts = facts(user, request.workspaceId(), request.boardId(), request.timeZone());
            answer = request.filter() != null
                    ? list(request.filter(), List.of(), facts, Ai.NOT_USED)
                    : understand(user, question, request.previous(), facts, why);
        }
        meters.counter("devflow.ai.project_ask", "kind", answer.kind().name(), "ai", answer.ai().state().name(),
                "reason", why.get().name().toLowerCase(Locale.ROOT)).increment();
        return answer;
    }

    /** Membership first, then a greeting without reading project data. */
    private ProjectAnswer greeting(UUID user, UUID workspace) {
        requireEnabled();
        membership.requireMember(user, workspace);
        lookupLimit.check(user, "project_lookup");
        return new ProjectAnswer(Kind.GREETING, false, null, null, null, null, null, null, Ai.NOT_USED);
    }

    /** Costs one AI turn. The figures are computed again, so the client cannot have the model explain other numbers. */
    public ProjectExplanation explain(UUID user, ProjectQuestionRequest request) {
        AskFacts facts = facts(user, request.workspaceId(), request.boardId(), request.timeZone());
        List<UUID> sprint = request.filter() == null || request.filter().sprint() == null
                || FilterEngine.NOBODY.equals(request.filter().sprint())
                        ? List.of() : List.of(UUID.fromString(request.filter().sprint()));
        ProjectAnswer.Figures figures = ProjectDigest.figures(facts, sprint, risks(facts)).orElseThrow(() ->
                AiApiException.notFound("AI_NO_ACTIVE_SPRINT", "There is no active sprint to explain."));
        aiLimit.check(user, AiFeature.PROJECT_EXPLANATION.tag());
        try {
            return model.explain(figures, request.language(), facts.zone());
        } catch (AiMalformedOutputException unusable) {
            log.warn("Sprint explanation unusable workspaceId={} reason={}", request.workspaceId(), unusable.getMessage());
            throw AiApiException.outputInvalid();
        }
    }

    private ProjectAnswer understand(UUID user, String question, ProjectFilter previous, AskFacts facts,
            AtomicReference<Interpretation.Why> why) {
        Interpretation read = QuestionRules.interpret(question, previous, facts);
        if (!(read instanceof Interpretation.Unknown unknown)) return answer(read, facts, Ai.NOT_USED);
        ProjectQuestions.Intent intent = ProjectQuestions.intent(question);
        if (intent == ProjectQuestions.Intent.GREETING) {
            return simple(Kind.GREETING, facts, null, null, Ai.NOT_USED);
        }
        if (intent == ProjectQuestions.Intent.PLAN) {
            Kind kind = properties.getPlanning().isEnabled() ? Kind.PLAN : Kind.CHAT;
            return simple(kind, facts, null, null, Ai.NOT_USED);
        }
        try {
            aiLimit.check(user, AiFeature.PROJECT_FILTER.tag());
        } catch (AiApiException limited) {
            return unknown(facts, unknown.rest(), new Ai(AiState.LIMITED, limited.retryAfterSeconds()));
        }
        try {
            Interpretation asked = model.read(question, previous, facts);
            if (asked instanceof Interpretation.Unknown unread) {
                why.set(unread.why());
                return unknown(facts, unknown.rest(), new Ai(AiState.USED, null));
            }
            return answer(asked, facts, new Ai(AiState.USED, null));
        } catch (AiMalformedOutputException unusable) {
            why.set(Interpretation.Why.MALFORMED);
            log.warn("Question filter unusable reason={}", unusable.getMessage());
            return unknown(facts, unknown.rest(), new Ai(AiState.USED, null));
        } catch (AiProviderUnavailableException | AiPromptRejectedException unavailable) {
            log.warn("Question filter unavailable exceptionType={}", unavailable.getClass().getSimpleName());
            return unknown(facts, unknown.rest(), new Ai(AiState.UNAVAILABLE, null));
        }
    }

    private ProjectAnswer answer(Interpretation read, AskFacts facts, Ai ai) {
        return switch (read) {
            case Interpretation.Filtered found -> list(found.filter(), found.changed(), facts, ai);
            case Interpretation.Changes ignored -> new ProjectAnswer(Kind.CHANGES, facts.git() != null, null,
                    ProjectDigest.changes(facts), null, null, null, null, ai);
            case Interpretation.Judgement judgement -> ProjectDigest.figures(facts, judgement.sprints(), risks(facts))
                    .map(figures -> new ProjectAnswer(Kind.JUDGEMENT, facts.git() != null, null, null, figures, null,
                            null, null, ai))
                    .orElseGet(() -> simple(Kind.MISSING, facts, null, ProjectAnswer.Missing.SPRINT, ai));
            case Interpretation.Choose choose -> simple(Kind.CHOICE, facts, choose.options(), null, ai);
            case Interpretation.Missing missing -> simple(Kind.MISSING, facts, null, missing.what(), ai);
            case Interpretation.Unknown unknown -> unknown(facts, unknown.rest(), ai);
        };
    }

    private static ProjectAnswer list(ProjectFilter filter, List<String> changed, AskFacts facts, Ai ai) {
        if (facts.git() == null && FilterEngine.needsGit(filter)) {
            throw AiApiException.serviceUnavailable("GITCI_DATA_UNAVAILABLE",
                    "Pull requests and CI could not be loaded. Please try again later.");
        }
        return new ProjectAnswer(Kind.LIST, facts.git() != null, FilterEngine.answer(filter, changed, facts), null,
                null, null, null, null, ai);
    }

    private static ProjectAnswer simple(Kind kind, AskFacts facts, List<ProjectAnswer.Option> options,
            ProjectAnswer.Missing missing, Ai ai) {
        return new ProjectAnswer(kind, facts.git() != null, null, null, null, options, missing, null, ai);
    }

    private static ProjectAnswer unknown(AskFacts facts, String rest, Ai ai) {
        return new ProjectAnswer(Kind.UNKNOWN, facts.git() != null, null, null, null, null, null, rest, ai);
    }

    /** Membership comes before everything else, so nobody learns whether a workspace or board exists. */
    private AskFacts facts(UUID user, UUID workspace, UUID boardId, String timeZone) {
        requireEnabled();
        ZoneId zone = ReaderTime.zone(timeZone, properties.getDefaultTimeZone());
        membership.requireMember(user, workspace);
        lookupLimit.check(user, "project_lookup");
        ProjectFacts project;
        try {
            project = board.findProjectFacts(workspace);
        } catch (RuntimeException failure) {
            log.error("Project facts could not be loaded workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        if (project.totalTasks() > project.tasks().size()) {
            // Every number would be wrong.
            throw AiApiException.conflict(TOO_LARGE, "This workspace has too many tasks to search here.");
        }
        if (boardId != null && project.boards().stream().noneMatch(found -> found.id().equals(boardId))) {
            throw AiApiException.notFound("BOARD_NOT_FOUND", "The board was not found.");
        }
        var people = new HashSet<UUID>();
        people.add(user);
        project.tasks().forEach(task -> people.addAll(task.assigneeIds()));
        return new AskFacts(project, gitFacts(workspace), names(people), user, boardId, workspace, clock.instant(),
                zone);
    }

    private void requireEnabled() {
        if (!properties.getProjectAsk().isEnabled()) {
            throw AiApiException.notFound("AI_FEATURE_DISABLED", "This feature is switched off.");
        }
    }

    /** Null when Git cannot tell the state of every task: a partial list would be read as a complete one. */
    private Map<UUID, TaskGitSummary> gitFacts(UUID workspace) {
        try {
            ProjectGitFacts facts = git.findProjectGitFacts(workspace);
            return facts.complete() ? facts.tasks().stream()
                    .collect(Collectors.toMap(TaskGitSummary::taskId, Function.identity(), (first, same) -> first)) : null;
        } catch (RuntimeException failure) {
            log.warn("Project Git facts could not be loaded workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            return null;
        }
    }

    private Map<UUID, String> names(HashSet<UUID> people) {
        try {
            return auth.findUsers(people).values().stream()
                    .filter(user -> user.displayName() != null && !user.displayName().isBlank())
                    .collect(Collectors.toMap(user -> user.id(), user -> user.displayName().strip()));
        } catch (RuntimeException failure) {
            log.warn("Member names could not be loaded exceptionType={}", failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
    }
}
