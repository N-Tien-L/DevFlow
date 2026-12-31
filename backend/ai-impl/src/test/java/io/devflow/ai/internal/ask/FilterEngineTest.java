package io.devflow.ai.internal.ask;

import static io.devflow.ai.internal.ask.Sample.filter;
import static io.devflow.ai.internal.ask.Sample.id;
import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import io.devflow.board.api.ProjectFacts;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FilterEngineTest {
    private final Sample sample = Sample.project();

    /** The questions of the wireframe with the tasks it shows for them. */
    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
            Việc ưu tiên cao của Minh Anh chưa xong ; T-013 T-017 T-018
            Việc của tôi trong 3 ngày tới           ; T-009 T-017 T-018
            PR nào đang mở?                         ; T-007 T-011 T-009 T-020 T-017
            Việc nào đang quá hạn?                  ; T-007 T-013
            Việc nào CI đang lỗi?                   ; T-007
            Việc nào đang bị chặn?                  ; T-018
            Việc nào chưa giao cho ai?              ; T-014 T-016
            Việc nào đang chờ duyệt?                ; T-011 T-009 T-020
            Việc quá hạn của Thu Hà                 ;
            """)
    void answersTheWireframeQuestions(String question, String keys) {
        var found = (Interpretation.Filtered) QuestionRules.interpret(question, null, sample.facts());
        assertThat(Sample.keys(found.filter(), sample.facts()))
                .isEqualTo(keys == null ? List.of() : List.of(keys.split(" ")));
    }

    @Test
    void answersTheWireframeFollowUp() {
        var found = (Interpretation.Filtered) QuestionRules.interpret("Thế còn Quốc Bảo?",
                filter("assignee=Minh Anh, status=OPEN, priority=HIGH_UP"), sample.facts());
        assertThat(Sample.keys(found.filter(), sample.facts())).containsExactly("T-007");
    }

    @Test
    void coversTheWorkspaceOnlyWhenAsked() {
        assertThat(Sample.keys(filter("due=OVERDUE"), sample.facts())).containsExactly("T-007", "T-013");
        sample.scope = null;
        assertThat(Sample.keys(filter("due=OVERDUE"), sample.facts())).containsExactly("T-007", "T-013", "T-021");
        sample.scope = Sample.INFRA;
        assertThat(Sample.keys(filter(""), sample.facts())).containsExactly("T-021", "T-022");
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
            due=THIS_WEEK        ; T-007 T-013 T-011 T-009 T-020 T-017 T-018
            due=NONE, status=OPEN; T-014 T-010 T-016
            sprint=none          ; T-010 T-016
            completed=LAST_7_DAYS; T-004 T-005 T-012
            text=vnpay           ; T-017 T-018
            text=T-01            ; T-013 T-012 T-011 T-017 T-018 T-015 T-014 T-010 T-016
            text=T-017           ; T-017
            label=back end       ; T-017
            status=DONE, due=OVERDUE;
            """)
    void appliesEveryCondition(String conditions, String keys) {
        sample.label("T-017", "Back End");
        assertThat(Sample.keys(filter(conditions), sample.facts()))
                .containsExactlyInAnyOrder(keys == null ? new String[0] : keys.split(" "));
    }

    @Test
    void judgesDueTimesInTheZoneOfTheReader() {
        sample.tasks.clear();
        due("T-001", "2027-01-01T16:59:00Z");
        due("T-002", "2027-01-01T17:00:00Z");
        due("T-003", "2027-01-01T02:59:00Z");
        due("T-004", "2027-01-04T16:59:00Z");
        due("T-005", "2027-01-04T17:00:00Z");
        due("T-006", "2027-01-03T17:00:00Z");
        due("T-007", "2026-12-27T17:00:00Z");
        due("T-008", "2026-12-27T16:59:00Z");
        assertThat(Sample.keys(filter("due=TODAY"), sample.facts())).containsExactly("T-003", "T-001");
        assertThat(Sample.keys(filter("due=OVERDUE"), sample.facts())).containsExactly("T-008", "T-007", "T-003");
        assertThat(Sample.keys(filter("due=SOON"), sample.facts()))
                .containsExactly("T-001", "T-002", "T-006", "T-004");
        assertThat(Sample.keys(filter("due=THIS_WEEK"), sample.facts()))
                .containsExactly("T-007", "T-003", "T-001", "T-002");
        // 23:30 on 1 January in Vietnam: the task of 23:59 is still not late.
        assertThat(Sample.keys(filter("due=OVERDUE"), sample.facts(Instant.parse("2027-01-01T16:30:00Z"))))
                .doesNotContain("T-001");
    }

    private void due(String key, String at) {
        sample.add(new ProjectFacts.Task(id(key), key, key, Sample.SHOP, "TODO", List.of(), Instant.parse(at), "LOW",
                null, null, null, List.of(), List.of()));
    }

    @Test
    void keepsLabelsInOtherScriptsApart() {
        sample.label("T-017", "日本");
        sample.label("T-018", "한국");
        assertThat(Sample.keys(filter("label=日本"), sample.facts())).containsExactly("T-017");
        assertThat(FilterEngine.labels(sample.facts())).containsExactlyInAnyOrder("日本", "한국");
    }

    @Test
    void sortsByDueDateThenPriorityThenKey() {
        sample.tasks.clear();
        sample.task("T-1000", "a", null, "TODO", "LOW", "2027-01-05", null, null);
        sample.task("T-999", "b", null, "TODO", "LOW", "2027-01-05", null, null);
        sample.task("T-003", "c", null, "TODO", "URGENT", "2027-01-05", null, null);
        sample.task("T-001", "d", null, "TODO", "URGENT", null, null, null);
        sample.add(new ProjectFacts.Task(id("e"), null, "e", Sample.SHOP, "TODO", List.of(),
                Instant.parse("2027-01-05T10:00:00Z"), "LOW", null, null, null, List.of(), List.of()));
        assertThat(FilterEngine.match(ProjectFilter.EMPTY, sample.facts())).extracting(ProjectFacts.Task::title)
                .containsExactly("c", "b", "a", "e", "d");
    }

    @Test
    void onlyAFailedRunOfTheNewestCommitIsAFailure() {
        sample.git("T-007", 8, "FAILED", null, true);
        sample.git("T-017", 12, "TIMED_OUT", null, false);
        assertThat(Sample.keys(filter("code=CI_FAILED"), sample.facts())).isEmpty();
        assertThat(view("T-007").ciStatus()).isNull();
        assertThat(view("T-017").ciStatus()).isEqualTo("TIMED_OUT");
    }

    @Test
    void worksWithoutGit() {
        sample.git = null;
        assertThat(FilterEngine.needsGit(filter("code=PR_OPEN"))).isTrue();
        assertThat(FilterEngine.needsGit(filter("due=OVERDUE"))).isFalse();
        assertThat(Sample.keys(filter("code=PR_OPEN"), sample.facts())).isEmpty();
        assertThat(Sample.keys(filter("code=CI_FAILED"), sample.facts())).isEmpty();
        assertThat(view("T-007")).extracting(ProjectAnswer.Task::prNumber, ProjectAnswer.Task::ciStatus)
                .containsExactly(null, null);
    }

    private ProjectAnswer.Task view(String key) {
        AskFacts facts = sample.facts();
        return FilterEngine.view(facts.tasks().stream().filter(task -> key.equals(task.key())).findFirst()
                .orElseThrow(), facts);
    }

    @Test
    void showsATaskWithNames() {
        assertThat(view("T-018")).isEqualTo(new ProjectAnswer.Task(id("T-018"), "T-018", "Hoàn tiền đơn VNPay",
                Sample.SHOP, "FreshCart", "TODO", List.of("Minh Anh"), Instant.parse("2027-01-03T10:00:00Z"), false,
                "HIGH", 5, "Sprint 4", null, null, null, List.of("T-017"), 0));
        assertThat(view("T-007")).satisfies(task -> {
            assertThat(task.overdue()).isTrue();
            assertThat(task.prNumber()).isEqualTo(8);
            assertThat(task.prStatus()).isEqualTo("OPEN");
            assertThat(task.ciStatus()).isEqualTo("FAILED");
        });
        sample.names.remove(Sample.QUOC_BAO);
        assertThat(view("T-007").assignees()).isEmpty();
    }

    @Test
    void anEmptyListSaysWhichConditionToDrop() {
        ProjectAnswer.TaskList list = FilterEngine.answer(filter("assignee=Thu Hà, status=OPEN, due=OVERDUE"),
                List.of(), sample.facts());
        assertThat(list.total()).isZero();
        assertThat(list.drops()).containsExactly(new ProjectAnswer.Drop("assignee", 2),
                new ProjectAnswer.Drop("due", 2));
        assertThat(FilterEngine.answer(filter("priority=URGENT"), List.of(), sample.facts()).drops()).isEmpty();
        assertThat(FilterEngine.answer(filter("due=OVERDUE, status=OPEN"), List.of(), sample.facts()).drops())
                .isEmpty();
    }

    @Test
    void countsEverythingButListsFifty() {
        for (int i = 100; i < 160; i++) {
            sample.task("T-" + i, "Late", null, "TODO", "LOW", "2026-12-01", null, 1);
        }
        ProjectAnswer.TaskList list = FilterEngine.answer(filter("status=OPEN"), List.of("status"), sample.facts());
        assertThat(list.total()).isEqualTo(71);
        assertThat(list.overdue()).isEqualTo(62);
        assertThat(list.tasks()).hasSize(50);
        assertThat(list.changed()).containsExactly("status");
    }

    @Test
    void offersTheChoicesOfTheScope() {
        sample.sprint("Sprint 3", Sample.SHOP, "COMPLETED", "2026-12-07", "2026-12-20");
        sample.sprint("Sprint 0", Sample.SHOP, "COMPLETED", "2026-10-01", "2026-10-14");
        sample.sprint("Sprint 4", Sample.INFRA, "PLANNED", "2027-01-04", "2027-01-17");
        sample.label("T-017", "backend", "API");
        sample.label("T-018", "Backend");
        ProjectAnswer.Choices choices = FilterEngine.answer(filter(""), List.of(), sample.facts()).choices();
        assertThat(choices.people()).extracting(ProjectAnswer.Named::name)
                .containsExactly("Minh Anh", "Gia Bảo", "Quốc Bảo", "Thu Hà");
        assertThat(choices.people()).extracting(ProjectAnswer.Named::current)
                .containsExactly(true, false, false, false);
        assertThat(choices.sprints()).extracting(ProjectAnswer.Named::name)
                .containsExactly("Sprint 4", "Sprint 5", "Sprint 3");
        assertThat(choices.sprints()).extracting(ProjectAnswer.Named::current).containsExactly(true, false, false);
        assertThat(choices.labels()).containsExactly("API", "backend");
        assertThat(FilterEngine.answer(filter("sprint=Sprint 0"), List.of(), sample.facts()).choices().sprints())
                .extracting(ProjectAnswer.Named::name).contains("Sprint 0");
        sample.scope = null;
        assertThat(FilterEngine.answer(filter(""), List.of(), sample.facts()).choices().sprints())
                .extracting(ProjectAnswer.Named::name).contains("Sprint 4 (FreshCart)", "Sprint 4 (Hạ tầng)");
    }
}
