package io.devflow.ai.internal.ask;

import io.devflow.ai.api.DeadlineRisks;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskData;
import io.devflow.ai.internal.risk.RiskInput;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.ProjectFacts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The deadline-risk label of each task in the scope of one request, computed from the loaded facts and the stored
 * completion pace. An unreadable pace leaves out only the SLOW_PACE rule.
 */
@Component
public class RiskLabels {

    private static final Logger log = LoggerFactory.getLogger(RiskLabels.class);

    private final DeadlineRiskRules rules;
    private final RiskData.Pace pace;
    private final AiProperties properties;

    @Autowired
    public RiskLabels(DeadlineRiskRules rules, ObjectProvider<RiskData.Pace> pace, AiProperties properties) {
        this(rules, pace.getIfAvailable(), properties);
    }

    RiskLabels(DeadlineRiskRules rules, RiskData.Pace pace, AiProperties properties) {
        this.rules = rules;
        this.pace = pace;
        this.properties = properties;
    }

    /** A task at risk and the label that explains it. */
    public record Labelled(ProjectFacts.Task task, DeadlineRiskRules.Label label) {
    }

    /** The tasks of the scope that are at risk, most severe first. */
    List<Labelled> labels(AskFacts facts) {
        long completions = 0;
        if (pace != null) {
            try {
                completions = pace.completionsSince(facts.workspaceId(),
                        facts.now().minus(properties.getRisk().getPaceWindow()));
            } catch (RuntimeException failure) {
                log.warn("Deadline risk labels pace read failed workspaceId={} exceptionType={}",
                        facts.workspaceId(), failure.getClass().getSimpleName());
            }
        }
        Instant now = facts.now();
        Instant end = now.plus(rules.lookAhead());
        long openDueInWindow = facts.project().tasks().stream()
                .filter(task -> task.dueAt() != null && isOpen(task) && !task.dueAt().isBefore(now)
                        && !task.dueAt().isAfter(end))
                .count();
        var labelled = new ArrayList<Labelled>();
        for (ProjectFacts.Task task : facts.tasks()) {
            ColumnStatusCategory status = category(task.status());
            if (status == null) {
                continue;
            }
            RiskInput input = new RiskInput(task.dueAt(), status, task.priority(), task.points(),
                    !task.blockers().isEmpty(), FilterEngine.isCiFailed(task, facts));
            rules.evaluate(input, now, facts.zone(), completions, openDueInWindow)
                    .ifPresent(label -> labelled.add(new Labelled(task, label)));
        }
        labelled.sort(Comparator
                .comparing((Labelled item) -> item.label().severity(), Comparator.reverseOrder())
                .thenComparing(item -> item.task().dueAt(), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(item -> item.task(), FilterEngine.byKey()));
        return List.copyOf(labelled);
    }

    static List<DeadlineRisks.Reason> reasons(DeadlineRiskRules.Label label) {
        return label.reasons().stream()
                .map(reason -> new DeadlineRisks.Reason(reason.reason().name(), reason.hours())).toList();
    }

    private static boolean isOpen(ProjectFacts.Task task) {
        ColumnStatusCategory status = category(task.status());
        return status != null && status != ColumnStatusCategory.DONE;
    }

    private static ColumnStatusCategory category(String status) {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case "TODO" -> ColumnStatusCategory.TODO;
            case "IN_PROGRESS" -> ColumnStatusCategory.IN_PROGRESS;
            case "IN_REVIEW" -> ColumnStatusCategory.IN_REVIEW;
            case "DONE" -> ColumnStatusCategory.DONE;
            default -> null;
        };
    }
}
