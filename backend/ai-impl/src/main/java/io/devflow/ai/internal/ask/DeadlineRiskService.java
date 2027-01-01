package io.devflow.ai.internal.ask;

import io.devflow.ai.api.DeadlineRisks;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.qa.ReaderTime;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Deadline-risk labels of one workspace or board: computed by fixed rules on every read, never by a model. A member
 * is checked before any data is read; an unreadable Board gives 503 and an unreadable Git keeps the labels without CI.
 */
@Service
public class DeadlineRiskService {

    private static final Logger log = LoggerFactory.getLogger(DeadlineRiskService.class);
    /** Its own bucket, so labels cannot use up the lookups of project questions. */
    private static final int LOOKUPS_PER_MINUTE = 60;

    private final BoardApi board;
    private final GitCiApi git;
    private final WorkspaceMembershipChecker membership;
    private final RiskLabels riskLabels;
    private final AiRateLimiter lookupLimit;
    private final AiProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    @Autowired
    DeadlineRiskService(BoardApi board, GitCiApi git, WorkspaceMembershipChecker membership, RiskLabels riskLabels,
            AiProperties properties, ObjectProvider<MeterRegistry> meters) {
        this(board, git, membership, riskLabels, properties, meters.getIfAvailable(SimpleMeterRegistry::new),
                Clock.systemUTC());
    }

    DeadlineRiskService(BoardApi board, GitCiApi git, WorkspaceMembershipChecker membership, RiskLabels riskLabels,
            AiProperties properties, MeterRegistry meters, Clock clock) {
        this.board = board;
        this.git = git;
        this.membership = membership;
        this.riskLabels = riskLabels;
        this.lookupLimit = new AiRateLimiter(LOOKUPS_PER_MINUTE, Duration.ofMinutes(1), meters);
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
    }

    public DeadlineRisks risks(UUID user, UUID workspace, UUID boardId, String timeZone) {
        requireEnabled();
        ZoneId zone = ReaderTime.zone(timeZone, properties.getDefaultTimeZone());
        membership.requireMember(user, workspace);
        lookupLimit.check(user, "deadline_risk_labels");
        ProjectFacts project = project(workspace);
        if (boardId != null && project.boards().stream().noneMatch(found -> found.id().equals(boardId))) {
            throw AiApiException.notFound("BOARD_NOT_FOUND", "The board was not found.");
        }
        Map<UUID, TaskGitSummary> gitFacts = gitFacts(workspace);
        AskFacts facts = new AskFacts(project, gitFacts, Map.of(), user, boardId, workspace, clock.instant(), zone);
        List<RiskLabels.Labelled> labelled = riskLabels.labels(facts);
        recordMetrics(labelled);
        log.info("Deadline risk labels workspaceId={} boardId={} labels={} gitKnown={}", workspace, boardId,
                labelled.size(), gitFacts != null);
        return new DeadlineRisks(gitFacts != null, labelled.stream().map(DeadlineRiskService::item).toList());
    }

    private void requireEnabled() {
        if (!properties.getRiskLabels().isEnabled()) {
            throw AiApiException.notFound("AI_FEATURE_DISABLED", "This feature is switched off.");
        }
    }

    private ProjectFacts project(UUID workspace) {
        ProjectFacts project;
        try {
            project = board.findProjectFacts(workspace);
        } catch (RuntimeException failure) {
            log.error("Deadline risk board facts could not be loaded workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        if (project.totalTasks() > project.tasks().size()) {
            throw AiApiException.conflict("AI_PROJECT_TOO_LARGE", "This workspace has too many tasks to search here.");
        }
        return project;
    }

    /** Null when Git cannot tell the state of every task: a partial list would be read as a complete one. */
    private Map<UUID, TaskGitSummary> gitFacts(UUID workspace) {
        try {
            ProjectGitFacts facts = git.findProjectGitFacts(workspace);
            return facts.complete() ? facts.tasks().stream()
                    .collect(Collectors.toMap(TaskGitSummary::taskId, Function.identity(), (first, same) -> first)) : null;
        } catch (RuntimeException failure) {
            log.warn("Deadline risk Git facts could not be loaded workspaceId={} exceptionType={}", workspace,
                    failure.getClass().getSimpleName());
            return null;
        }
    }

    private static DeadlineRisks.Item item(RiskLabels.Labelled labelled) {
        return new DeadlineRisks.Item(labelled.task().id(), labelled.label().severity().name(),
                RiskLabels.reasons(labelled.label()));
    }

    private void recordMetrics(List<RiskLabels.Labelled> labelled) {
        for (RiskLabels.Labelled item : labelled) {
            meters.counter("devflow.ai.risk_labels",
                    "severity", item.label().severity().name().toLowerCase(Locale.ROOT)).increment();
        }
    }
}
