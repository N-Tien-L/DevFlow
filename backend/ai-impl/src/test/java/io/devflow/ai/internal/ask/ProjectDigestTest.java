package io.devflow.ai.internal.ask;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectHome;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.risk.DeadlineRiskRules;
import io.devflow.ai.internal.risk.RiskData;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProjectDigestTest {
    private final Sample sample = Sample.project();

    private List<String> items(List<ProjectAnswer.Change> changes) {
        return changes.stream().map(change -> change.key() + " " + change.kind()
                + (change.status() == null ? "" : " " + change.status())
                + (change.detail() == null ? "" : " " + change.detail())).toList();
    }

    @Test
    void summarisesTheWeekOfTheWireframe() {
        ProjectAnswer.Changes changes = ProjectDigest.changes(sample.facts());
        assertThat(changes.completed()).isEqualTo(3);
        assertThat(changes.ciFailed()).isEqualTo(1);
        assertThat(items(changes.items())).containsExactly("T-007 CI_FAILED #8", "T-009 MOVED IN_REVIEW",
                "T-018 BLOCKED T-017", "T-012 COMPLETED", "T-005 COMPLETED", "T-017 DUE_CHANGED", "T-004 COMPLETED");
    }

    @Test
    void homeShowsWhatNeedsAttention() {
        ProjectHome home = ProjectDigest.home(sample.facts(), List.of());
        assertThat(List.of(home.overdue(), home.ciFailing(), home.blocked(), home.unassigned()))
                .containsExactly(2, 1, 1, 2);
        assertThat(home.gitKnown()).isTrue();
        assertThat(items(home.changes()))
                .containsExactly("T-007 CI_FAILED #8", "T-009 MOVED IN_REVIEW", "T-018 BLOCKED T-017");
    }

    @Test
    void yesterdayStartsAtMidnightOfTheReader() {
        sample.changes.clear();
        sample.git.clear();
        sample.change("T-010", "CREATE", null, null, List.of(), "2026-12-30T17:00:00Z");
        sample.change("T-016", "CREATE", null, null, List.of(), "2026-12-30T16:59:59Z");
        assertThat(items(ProjectDigest.home(sample.facts(), List.of()).changes())).containsExactly("T-010 CREATED");
    }

    @Test
    void keepsOneItemPerTaskAndKind() {
        sample.changes.clear();
        sample.git.clear();
        sample.move("T-012", "IN_REVIEW", "DONE", "2026-12-31T09:00:00Z");
        sample.move("T-012", "DONE", "IN_REVIEW", "2026-12-31T08:00:00Z");
        sample.move("T-012", "TODO", "DONE", "2026-12-31T07:00:00Z");
        sample.move("T-012", "TODO", "IN_PROGRESS", "2026-12-31T06:00:00Z");
        sample.move("T-011", "TODO", "TODO", "2026-12-31T05:00:00Z");
        sample.change("T-011", "UPDATE", null, null, List.of("title"), "2026-12-31T04:00:00Z");
        sample.change("T-011", "LINK_CREATED", null, null, List.of("links"), "2026-12-31T03:00:00Z");
        sample.change("T-011", "LINK_DELETED", null, null, List.of("links"), "2026-12-31T02:00:00Z");
        sample.change("T-021", "CREATE", null, null, List.of(), "2026-12-31T01:00:00Z");
        sample.change("T-010", "CREATE", null, null, List.of(), "2026-12-25T03:00:00Z");
        sample.change("T-016", "CREATE", null, null, List.of(), "2026-12-25T02:59:59Z");
        assertThat(items(ProjectDigest.changes(sample.facts()).items()))
                .containsExactly("T-012 COMPLETED", "T-012 REOPENED", "T-010 CREATED");
    }

    @Test
    void aLinkMayBeRecordedOnTheBlockingTask() {
        sample.changes.clear();
        sample.git.clear();
        sample.change("T-017", "LINK_CREATED", null, null, List.of("links"), "2026-12-31T03:00:00Z");
        assertThat(items(ProjectDigest.changes(sample.facts()).items())).containsExactly("T-018 BLOCKED T-017");
    }

    @Test
    void listsAtMostTwentyChanges() {
        for (int i = 100; i < 130; i++) {
            sample.task("T-" + i, "New", null, "TODO", "LOW", null, null, 1);
            sample.change("T-" + i, "CREATE", null, null, List.of(), "2026-12-31T10:00:00Z");
        }
        assertThat(ProjectDigest.changes(sample.facts()).items()).hasSize(20);
        assertThat(ProjectDigest.home(sample.facts(), List.of()).changes()).hasSize(5);
    }

    @Test
    void figuresOfTheActiveSprint() {
        ProjectAnswer.Figures figures = figures().orElseThrow();
        assertThat(figures).usingRecursiveComparison().ignoringFields("atRisk").isEqualTo(new ProjectAnswer.Figures(
                Sample.SPRINT_4, "Sprint 4", "POINTS", 40, 10, 10, LocalDate.parse("2027-01-03"), 2, List.of()));
        assertThat(figures.atRisk()).extracting(ProjectAnswer.Task::key)
                .containsExactly("T-007", "T-013", "T-018", "T-017");
    }

    @Test
    void countsTasksWhenPointsAreMissing() {
        sample.task("T-040", "No points", null, "TODO", "LOW", null, Sample.SPRINT_4, null);
        ProjectAnswer.Figures figures = figures().orElseThrow();
        assertThat(List.of(figures.unit(), figures.total(), figures.done())).containsExactly("TASKS", 11, 3);
        assertThat(ProjectDigest.figures(sample.facts(Instant.parse("2027-01-09T03:00:00Z")), List.of(), List.of()).orElseThrow().daysLeft())
                .isZero();
    }

    @Test
    void theSprintThatEndsFirstStandsForTheWorkspace() {
        sample.sprint("Hạ tầng 1", Sample.INFRA, "ACTIVE", "2026-12-21", "2027-01-02");
        assertThat(figures().orElseThrow().sprintName()).isEqualTo("Sprint 4");
        sample.scope = null;
        assertThat(figures().orElseThrow().sprintName()).isEqualTo("Hạ tầng 1");
    }

    @Test
    void anEmptyProjectHasNothingToShow() {
        Sample empty = Sample.empty();
        empty.git = null;
        assertThat(ProjectDigest.home(empty.facts(), List.of())).isEqualTo(new ProjectHome(false, 0, 0, 0, 0, 0, List.of(), List.of()));
        assertThat(ProjectDigest.changes(empty.facts())).isEqualTo(new ProjectAnswer.Changes(0, 0, List.of(), false));
        assertThat(ProjectDigest.figures(empty.facts(), List.of(), List.of())).isEmpty();
    }

    private java.util.Optional<ProjectAnswer.Figures> figures(java.util.UUID... among) {
        return ProjectDigest.figures(sample.facts(), List.of(among), List.of());
    }

    @Test
    void theFiguresAreOfTheSprintThatWasMeant() {
        sample.scope = null;
        sample.sprint("Hạ tầng 1", Sample.INFRA, "ACTIVE", "2026-12-21", "2027-01-02");
        assertThat(figures(Sample.SPRINT_4).orElseThrow().sprintName()).contains("Sprint 4");
        assertThat(figures(Sample.SPRINT_5)).isEmpty();
    }

    @Test
    void aNewLinkIsLeftOutWhenEitherSideMayBeTheBlockedOne() {
        // T-018 waits for T-017, and T-030 for T-018: the history of T-018 does not say which link is new.
        sample.task("T-030", "Waits too", null, "TODO", "LOW", null, null, 1, "T-018");
        assertThat(ProjectDigest.changes(sample.facts()).items()).extracting(ProjectAnswer.Change::kind)
                .doesNotContain("BLOCKED");
    }

    @Test
    void theSprintOutlookOrdersTasksByRiskSeverityFirst() {
        Sample sample = Sample.empty();
        sample.sprint("Sprint 4", Sample.SHOP, "ACTIVE", "2026-12-28", "2027-01-03");
        sample.task("T-001", "In review", Sample.MINH_ANH, "IN_REVIEW", "HIGH", "2027-01-01", Sample.SPRINT_4, 3);
        sample.task("T-002", "CI only", Sample.MINH_ANH, "TODO", "LOW", "2027-01-06", Sample.SPRINT_4, 3);
        sample.git("T-002", 9, "FAILED", "2026-12-31T08:00:00Z", false);
        AiProperties properties = new AiProperties();
        RiskLabels labels = new RiskLabels(new DeadlineRiskRules(properties), (RiskData.Pace) null, properties);
        AskFacts facts = sample.facts();

        ProjectAnswer.Figures figures = ProjectDigest.figures(facts, List.of(), labels.labels(facts)).orElseThrow();

        assertThat(figures.atRisk()).extracting(ProjectAnswer.Task::key).containsExactly("T-001", "T-002");
    }

    @Test
    void saysWhenThereAreMoreChanges() {
        assertThat(ProjectDigest.changes(sample.facts()).more()).isFalse();
        for (int i = 100; i < 200; i++) {
            sample.task("T-" + i, "Task " + i, null, "TODO", "LOW", null, null, 1);
            sample.change("T-" + i, "CREATE", null, null, List.of(), "2026-12-31T05:00:00Z");
        }
        assertThat(ProjectDigest.changes(sample.facts()).more()).isTrue();
    }
}
