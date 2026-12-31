package io.devflow.ai.internal.ask;

import static io.devflow.ai.internal.ask.Sample.filter;
import static io.devflow.ai.internal.ask.Sample.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import io.devflow.ai.api.ProjectAnswer;
import io.devflow.ai.api.ProjectFilter;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class QuestionRulesTest {
    private static final Interpretation NO_PERSON = new Interpretation.Missing(ProjectAnswer.Missing.PERSON);
    private static final Interpretation NO_SPRINT = new Interpretation.Missing(ProjectAnswer.Missing.SPRINT);
    private static final Interpretation NO_REVIEWERS = new Interpretation.Missing(ProjectAnswer.Missing.REVIEWERS);

    private final Sample sample = Sample.project();

    QuestionRulesTest() {
        sample.label("T-017", "Backend", "Thanh toán");
        sample.label("T-009", "front-end");
    }

    private Interpretation ask(String question) {
        return QuestionRules.interpret(question, null, sample.facts());
    }

    private void understands(String question, String expected) {
        assertThat(ask(question)).as(question)
                .isEqualTo(new Interpretation.Filtered(filter(expected), List.of()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
            Việc ưu tiên cao của Minh Anh chưa xong ; assignee=Minh Anh, status=OPEN, priority=HIGH_UP
            viec uu tien cao cua minh anh chua xong ; assignee=Minh Anh, status=OPEN, priority=HIGH_UP
            Việc của tôi trong 3 ngày tới           ; assignee=Minh Anh, status=OPEN, due=SOON
            viec cua toi trong 3 ngay toi           ; assignee=Minh Anh, status=OPEN, due=SOON
            Việc của mình                           ; assignee=Minh Anh, status=OPEN
            viec cua minh                           ; assignee=Minh Anh, status=OPEN
            Công việc của tôi là gì?                ; assignee=Minh Anh, status=OPEN
            Tôi còn việc gì?                        ; assignee=Minh Anh, status=OPEN
            Tôi đang làm gì?                        ; assignee=Minh Anh, status=IN_PROGRESS
            Tôi cần làm gì hôm nay?                 ; assignee=Minh Anh, status=OPEN, due=TODAY
            Cho tôi xem việc quá hạn                ; due=OVERDUE
            cho minh xem cac viec qua han voi       ; due=OVERDUE
            Việc nào đang quá hạn?                  ; due=OVERDUE
            viec nao dang bi tre han                ; due=OVERDUE
            Có việc nào quá hạn không?              ; due=OVERDUE
            Có bao nhiêu việc quá hạn?              ; due=OVERDUE
            Thẻ nào trễ hạn rồi?                    ; due=OVERDUE
            the nao qua han                         ; due=OVERDUE
            Việc quá hạn của Thu Hà                 ; assignee=Thu Hà, status=OPEN, due=OVERDUE
            Thu Hà đang làm gì                      ; assignee=Thu Hà, status=IN_PROGRESS
            Việc Hà phụ trách                       ; assignee=Thu Hà, status=OPEN
            việc giao cho Hà                        ; assignee=Thu Hà, status=OPEN
            việc của chị Hà                         ; assignee=Thu Hà, status=OPEN
            Tuần này Thu Hà đã xong gì?             ; assignee=Thu Hà, completed=LAST_7_DAYS
            Việc nào vừa xong?                      ; completed=LAST_7_DAYS
            Việc hoàn thành tuần này                ; completed=LAST_7_DAYS
            viec da xong trong 7 ngay qua           ; completed=LAST_7_DAYS
            Việc nào sắp đến hạn?                   ; due=SOON
            sap den han                             ; due=SOON
            Hạn trong 3 ngày                        ; due=SOON
            Việc đến hạn hôm nay                    ; due=TODAY
            Việc nào phải xong trong tuần này?      ; status=OPEN, due=THIS_WEEK
            Việc đến hạn tuần này                   ; due=THIS_WEEK
            viec tuan nay                           ; due=THIS_WEEK
            Việc chưa có hạn                        ; due=NONE
            việc nào không có deadline              ; due=NONE
            Việc khẩn cấp                           ; priority=URGENT
            viec gap                                ; priority=URGENT
            Việc gấp và quan trọng                  ; priority=URGENT
            Việc quan trọng chưa làm                ; priority=HIGH_UP, status=TODO
            Việc ưu tiên thấp                       ; priority=LOW
            Việc ưu tiên trung bình                 ; priority=MEDIUM
            Việc nào đang chờ duyệt?                ; status=IN_REVIEW
            viec cho review                         ; status=IN_REVIEW
            Việc chờ duyệt của tôi                  ; assignee=Minh Anh, status=IN_REVIEW
            Việc nào đã hoàn thành?                 ; status=DONE
            Việc chưa bắt đầu                       ; status=TODO
            Việc đang làm chưa xong                 ; status=IN_PROGRESS
            Sprint này còn việc gì?                 ; status=OPEN, sprint=Sprint 4
            Việc trong sprint 5                     ; sprint=Sprint 5
            việc trong sprint sau                   ; sprint=Sprint 5
            sprint toi co gi                        ; sprint=Sprint 5
            Việc ngoài sprint                       ; sprint=none
            việc chưa vào sprint nào                ; sprint=none
            Việc nào chưa giao cho ai?              ; assignee=none, status=OPEN
            viec chua co nguoi lam                  ; assignee=none, status=OPEN
            Việc nào chưa ai nhận                   ; assignee=none, status=OPEN
            Việc nào CI đang lỗi?                   ; code=CI_FAILED
            viec nao dang loi ci                    ; code=CI_FAILED
            PR nào đang mở?                         ; code=PR_OPEN
            PR của Thu Hà đang mở                   ; assignee=Thu Hà, status=OPEN, code=PR_OPEN
            Việc nào đang bị chặn?                  ; blocked=YES
            Ai đang làm T-017?                      ; text=T-017
            t17                                     ; text=T-017
            T-017 xong chưa                         ; text=T-017
            Việc VNPay                              ; text=VNPay
            Việc VNPay của tôi chưa xong            ; assignee=Minh Anh, status=OPEN, text=VNPay
            Việc về báo cáo thuế                    ; text=báo cáo thuế
            việc liên quan đến kho đang chờ duyệt   ; status=IN_REVIEW, text=kho
            việc về “hoàn tiền” chưa xong           ; status=OPEN, text=hoàn tiền
            viec bao cao doanh thu                  ; text=bao cao doanh thu
            Việc tìm kiếm không dấu                 ; text=tìm kiếm không dấu
            Việc có nhãn backend                    ; label=Backend
            viec gan nhan thanh toan qua han        ; label=Thanh toán, due=OVERDUE
            Việc quá hạn mà chưa giao               ; assignee=none, status=OPEN, due=OVERDUE
            Liệt kê giúp mình các việc quá hạn nhé  ; due=OVERDUE
            Mọi việc của Thu Hà                     ; assignee=Thu Hà, status=OPEN
            Tất cả công việc                        ;
            """)
    void understandsVietnamese(String question, String expected) {
        understands(question, expected == null ? "" : expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', quoteCharacter = '`', textBlock = """
            What are my tasks?                      ; assignee=Minh Anh, status=OPEN
            Show me my overdue tasks                ; assignee=Minh Anh, status=OPEN, due=OVERDUE
            What's assigned to me?                  ; assignee=Minh Anh, status=OPEN
            What am I working on?                   ; assignee=Minh Anh, status=IN_PROGRESS
            Tasks of Thu Ha                         ; assignee=Thu Hà, status=OPEN
            Thu Hà's tasks                          ; assignee=Thu Hà, status=OPEN
            tasks assigned to Ha                    ; assignee=Thu Hà, status=OPEN
            What is Thu Ha working on               ; assignee=Thu Hà, status=IN_PROGRESS
            Which tasks are overdue?                ; due=OVERDUE
            How many tasks are overdue              ; due=OVERDUE
            unfinished high priority tasks          ; status=OPEN, priority=HIGH_UP
            Which important tasks are not done?     ; status=OPEN, priority=HIGH_UP
            Any urgent tasks for me?                ; assignee=Minh Anh, status=OPEN, priority=URGENT
            urgent tasks                            ; priority=URGENT
            tasks due today                         ; due=TODAY
            What is due soon?                       ; due=SOON
            tasks due in the next 3 days            ; due=SOON
            my tasks this week                      ; assignee=Minh Anh, status=OPEN, due=THIS_WEEK
            tasks with no due date                  ; due=NONE
            What is left in this sprint?            ; status=OPEN, sprint=Sprint 4
            tasks in sprint 5                       ; sprint=Sprint 5
            next sprint                             ; sprint=Sprint 5
            Which tasks are in the backlog?         ; sprint=none
            tasks not in any sprint                 ; sprint=none
            Which tasks are failing CI?             ; code=CI_FAILED
            Is the CI broken?                       ; code=CI_FAILED
            open PRs                                ; code=PR_OPEN
            Which pull requests are open?           ; code=PR_OPEN
            my open pull requests                   ; assignee=Minh Anh, status=OPEN, code=PR_OPEN
            blocked tasks                           ; blocked=YES
            unassigned tasks                        ; assignee=none, status=OPEN
            tasks completed this week               ; completed=LAST_7_DAYS
            recently finished tasks                 ; completed=LAST_7_DAYS
            tasks done by Thu Hà                    ; assignee=Thu Hà, status=DONE
            tasks waiting for review                ; status=IN_REVIEW
            tasks not started yet in this sprint    ; status=TODO, sprint=Sprint 4
            tasks about refunds                     ; text=refunds
            VNPay tasks                             ; text=VNPay
            tasks with label backend                ; label=Backend
            the front-end label                     ; label=front-end
            Who is working on T-17?                 ; text=T-017
            is T-017 done?                          ; text=T-017
            low priority tasks                      ; priority=LOW
            all tasks                               ;
            """)
    void understandsEnglish(String question, String expected) {
        understands(question, expected == null ? "" : expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "xin chào", "hello", "Bạn khỏe không?", "cảm ơn nhé", "bạn là ai", "hôm nay thời tiết thế nào",
        "tell me a joke",
        "Viết giúp tôi mô tả cho T-017", "Tạo việc cho Thu Hà", "Xóa các việc quá hạn", "Giao T-017 cho Thu Hà",
        "Lập kế hoạch cho sprint sau", "việc quá hạn mà Lan nói hôm qua", "việc không quá hạn", "việc chưa quá hạn",
        "việc quá hạn 5 ngày", "việc quá hạn hoặc bị chặn", "tasks that are not overdue", "tasks not assigned to me",
        "việc bị chặn bởi T-017", "việc của Quốc Bảo và Thu Hà", "việc không phải của tôi", "việc quan trọng nhất",
        "Ai có nhiều việc nhất?", "việc xong hôm nay", "việc tháng trước", "việc của Thu Hà ngoài sprint này",
        "việc không thuộc sprint hiện tại", "việc trong sprint 9", "Quốc Bảo có gì mới?", "T-017 có kịp không?",
        "sprint 5 có kịp không", "việc mới của Thu Hà", "PR của Thu Hà", "việc về VNPay chưa quá hạn",
        "việc ưu tiên cao và ưu tiên thấp", "T-017 và T-018", "đến hạn T6", "việc", "", "???", "日本", "việc của tôi 日本",
        "việc này", "blocked by Thu Hà", "close T-017", "việc đang chờ của tôi", "tasks due next week",
        "việc gặp Lan", "việc đã giao cho Thu Hà tuần này", "việc tôi giao cho Thu Hà", "CI không lỗi",
        "việc không có nhãn backend", "tasks except mine",
        "Sprint này thế nào?", "liệt kê việc quá hạn cho tôi", "list overdue tasks for me",
        "việc của khách hàng nào quá hạn 2 tuần",
        "không có việc nào quá hạn à"
    })
    void leavesWhatItDoesNotFullyUnderstand(String question) {
        assertThat(ask(question)).as(question).isInstanceOf(Interpretation.Unknown.class);
    }

    /** The buttons of the opening screen, which must never cost a model call. */
    @ParameterizedTest
    @CsvSource(delimiter = ';', textBlock = """
            Việc của tôi                ; assignee=Minh Anh, status=OPEN
            Việc nào đang quá hạn       ; due=OVERDUE
            Việc nào CI đang lỗi        ; code=CI_FAILED
            Việc nào đang bị chặn       ; blocked=YES
            Việc nào chưa giao cho ai   ; assignee=none, status=OPEN
            PR nào đang mở              ; code=PR_OPEN
            Which tasks are overdue     ; due=OVERDUE
            Which tasks have failing CI ; code=CI_FAILED
            Which tasks are blocked     ; blocked=YES
            Which tasks are unassigned  ; assignee=none, status=OPEN
            """)
    void answersTheHomeButtons(String question, String expected) {
        understands(question, expected);
        understands(question + "?", expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "?"})
    void answersTheHomeButtonsThatAreNoList(String end) {
        assertThat(ask("Hôm qua có gì thay đổi" + end)).isEqualTo(new Interpretation.Changes());
        assertThat(ask("Sprint này có kịp không" + end))
                .isEqualTo(new Interpretation.Judgement(List.of(Sample.SPRINT_4)));
    }

    @Test
    void namesTheWordsItCouldNotUse() {
        assertThat(ask("việc quá hạn mà Lan nói hôm qua")).isEqualTo(new Interpretation.Unknown("Lan nói hôm qua"));
        assertThat(ask("việc nào")).isEqualTo(new Interpretation.Unknown(""));
        assertThat(ask("việc ưu tiên cao và ưu tiên thấp")).isEqualTo(new Interpretation.Unknown("ưu tiên thấp"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Tuần này có gì mới?", "tuan nay co gi moi", "Có gì thay đổi không?", "Sprint này có gì mới",
        "Dự án có gì mới?",
        "Cho tôi xem các thay đổi gần đây", "hôm qua có gì mới", "What's new?", "what changed this week",
        "What has changed since yesterday?", "Show me the latest changes", "recent updates"
    })
    void recognisesWhatChanged(String question) {
        assertThat(ask(question)).as(question).isEqualTo(new Interpretation.Changes());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Sprint này có kịp không?", "sprint nay co kip khong", "Sprint này có xong kịp không", "Có kịp hạn không?",
        "Dự án có đúng hạn không?", "Liệu chúng ta có kịp sprint 4 không", "Sprint này xong chưa?",
        "Will we finish this sprint?", "Are we on track?", "Is the sprint on track?", "Will we make it?",
        "Can we finish sprint 4 on time?", "Will the sprint be done in time?"
    })
    void recognisesAJudgement(String question) {
        assertThat(ask(question)).as(question).isInstanceOfSatisfying(Interpretation.Judgement.class,
                judgement -> assertThat(judgement.sprints()).isSubsetOf(Sample.SPRINT_4));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "PR nào đang chờ tôi review?", "pr nao dang cho toi review", "việc nào chờ mình duyệt", "PR chờ Thu Hà duyệt",
        "Tôi cần review PR nào?", "Which PRs are waiting for my review?", "PRs that need my review",
        "review requests", "who is reviewing T-017"
    })
    void saysThatReviewersAreNotStored(String question) {
        assertThat(ask(question)).as(question).isEqualTo(NO_REVIEWERS);
    }

    @Test
    void offersEverybodyWhoSharesAName() {
        assertThat(ask("Việc của Bảo")).isEqualTo(new Interpretation.Choose(List.of(
                new ProjectAnswer.Option("Gia Bảo", filter("assignee=Gia Bảo, status=OPEN")),
                new ProjectAnswer.Option("Quốc Bảo", filter("assignee=Quốc Bảo, status=OPEN")))));
        assertThat(ask("bao co bao nhieu viec da xong")).isEqualTo(new Interpretation.Choose(List.of(
                new ProjectAnswer.Option("Gia Bảo", filter("assignee=Gia Bảo, status=DONE")),
                new ProjectAnswer.Option("Quốc Bảo", filter("assignee=Quốc Bảo, status=DONE")))));
        assertThat(ask("việc của Bảo mà khách nói")).isInstanceOf(Interpretation.Unknown.class);
    }

    @Test
    void offersTwoPeopleWithTheSameFullName() {
        sample.names.put(id("other"), "Thu Hà");
        assertThat(ask("việc quá hạn của Thu Hà")).isInstanceOfSatisfying(Interpretation.Choose.class, choose -> {
            assertThat(choose.options()).extracting(ProjectAnswer.Option::label).containsExactly("Thu Hà", "Thu Hà");
            assertThat(choose.options()).extracting(option -> option.filter().assignee())
                    .containsExactlyInAnyOrder(Sample.THU_HA.toString(), id("other").toString());
            assertThat(choose.options()).allSatisfy(option -> assertThat(option.filter().due()).isEqualTo("OVERDUE"));
        });
    }

    @Test
    void aCompleteNameBeatsALongerOne() {
        sample.names.put(id("long"), "Nguyễn Thu Hà");
        understands("việc của Thu Hà", "assignee=Thu Hà, status=OPEN");
        understands("việc của Nguyễn Thu Hà", "assignee=long, status=OPEN");
        assertThat(ask("việc của Hà")).isInstanceOf(Interpretation.Choose.class);
    }

    @Test
    void tellsMinhFromTheCaller() {
        sample.names.put(id("Quang Minh"), "Quang Minh");
        sample.names.put(Sample.MINH_ANH, "Trần Minh Anh");
        sample.caller = Sample.THU_HA;
        understands("việc của Minh", "assignee=Quang Minh, status=OPEN");
        understands("việc của mình", "assignee=Thu Hà, status=OPEN");
        understands("việc của Minh Anh", "assignee=Minh Anh, status=OPEN");
        understands("viec cua minh anh", "assignee=Minh Anh, status=OPEN");
        understands("Minh's tasks", "assignee=Quang Minh, status=OPEN");
        assertThat(ask("viec cua minh")).isInstanceOfSatisfying(Interpretation.Choose.class,
                choose -> assertThat(choose.options()).extracting(ProjectAnswer.Option::label)
                        .containsExactly("Quang Minh", "Thu Hà"));
    }

    @Test
    void findsNamesThatAreAlsoCommonWords() {
        sample.names.put(id("Tien Lam"), "Tien Lam");
        sample.names.put(id("Hải Đăng"), "Hải Đăng");
        sample.names.put(id("John Smith"), "John Smith");
        understands("việc của Lam", "assignee=Tien Lam, status=OPEN");
        understands("việc của Lâm", "assignee=Tien Lam, status=OPEN");
        understands("việc Lam đang làm", "assignee=Tien Lam, status=IN_PROGRESS");
        understands("việc Tiến Lâm đang làm", "assignee=Tien Lam, status=IN_PROGRESS");
        understands("Đăng đang làm gì", "assignee=Hải Đăng, status=IN_PROGRESS");
        understands("viec dang qua han", "due=OVERDUE");
        understands("việc đang làm", "status=IN_PROGRESS");
        understands("John's overdue tasks", "assignee=John Smith, status=OPEN, due=OVERDUE");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "việc của Lan", "việc quá hạn của Nguyễn Văn Khoa", "Lan's tasks", "tasks of Lan",
        "overdue tasks assigned to Khoa",
        "việc giao cho Khoa", "việc của Minh"
    })
    void saysThatNobodyHasTheName(String question) {
        sample.names.put(Sample.MINH_ANH, "Trần Mỹ Anh");
        // "Lan" is not found in "lần".
        sample.task("T-030", "Đăng nhập lần đầu", null, "TODO", "LOW", null, null, 1);
        assertThat(ask(question)).as(question).isEqualTo(NO_PERSON);
    }

    @Test
    void followUpsKeepWhatTheyDoNotMention() {
        ProjectFilter first = filter("assignee=Minh Anh, status=OPEN, priority=HIGH_UP");
        followUp("Thế còn Quốc Bảo?", first, "assignee=Quốc Bảo, status=OPEN, priority=HIGH_UP", "assignee");
        followUp("the con quoc bao", first, "assignee=Quốc Bảo, status=OPEN, priority=HIGH_UP", "assignee");
        followUp("Còn của Thu Hà thì sao?", first, "assignee=Thu Hà, status=OPEN, priority=HIGH_UP", "assignee");
        followUp("What about Thu Ha?", first, "assignee=Thu Hà, status=OPEN, priority=HIGH_UP", "assignee");
        followUp("Thế còn việc quá hạn?", first, "assignee=Minh Anh, status=OPEN, priority=HIGH_UP, due=OVERDUE",
                "due");
        followUp("and overdue?", first, "assignee=Minh Anh, status=OPEN, priority=HIGH_UP, due=OVERDUE",
                "due");
        followUp("còn sprint sau thì sao", filter("status=OPEN, sprint=Sprint 4"), "status=OPEN, sprint=Sprint 5",
                "sprint");
        followUp("Thế còn việc chưa giao?", filter("due=NONE"), "due=NONE, assignee=none, status=OPEN", "assignee",
                "status");
        followUp("Thế còn việc xong tuần này?", first, "assignee=Minh Anh, priority=HIGH_UP, completed=LAST_7_DAYS",
                "completed", "status");
        followUp("Thế còn Minh Anh?", first, "assignee=Minh Anh, status=OPEN, priority=HIGH_UP");
    }

    private void followUp(String question, ProjectFilter previous, String expected, String... changed) {
        assertThat(QuestionRules.interpret(question, previous, sample.facts())).as(question)
                .isEqualTo(new Interpretation.Filtered(filter(expected), List.of(changed)));
    }

    @Test
    void anAmbiguousFollowUpKeepsTheOtherConditions() {
        assertThat(QuestionRules.interpret("Thế còn Bảo?", filter("due=OVERDUE"), sample.facts()))
                .isEqualTo(new Interpretation.Choose(List.of(
                        new ProjectAnswer.Option("Gia Bảo", filter("assignee=Gia Bảo, due=OVERDUE")),
                        new ProjectAnswer.Option("Quốc Bảo", filter("assignee=Quốc Bảo, due=OVERDUE")))));
    }

    @Test
    void aFullQuestionAfterAnAnswerStartsAnew() {
        ProjectFilter first = filter("assignee=Minh Anh, status=OPEN");
        followUp("Việc nào đang bị chặn?", first, "blocked=YES");
        followUp("Còn việc nào quá hạn?", first, "status=OPEN, due=OVERDUE");
        assertThat(QuestionRules.interpret("Tuần này có gì mới?", first, sample.facts()))
                .isEqualTo(new Interpretation.Changes());
        understands("Thế còn Quốc Bảo?", "assignee=Quốc Bảo, status=OPEN");
        understands("What about Thu Hà?", "assignee=Thu Hà, status=OPEN");
        assertThat(QuestionRules.interpret("Thế còn chuyện kia?", first, sample.facts()))
                .isInstanceOf(Interpretation.Unknown.class);
    }

    @Test
    void sprintsDependOnTheScope() {
        sample.scope = Sample.INFRA;
        assertThat(ask("việc trong sprint này")).isEqualTo(NO_SPRINT);
        assertThat(ask("việc trong sprint 4")).isInstanceOf(Interpretation.Unknown.class);
        sample.sprint("Sprint 4", Sample.INFRA, "ACTIVE", "2026-12-21", "2027-01-03");
        sample.scope = null;
        assertThat(ask("việc chưa xong trong sprint này")).isInstanceOfSatisfying(Interpretation.Choose.class,
                choose -> {
                    assertThat(choose.options()).extracting(ProjectAnswer.Option::label)
                            .containsExactly("Sprint 4 (FreshCart)", "Sprint 4 (Hạ tầng)");
                    assertThat(choose.options()).allSatisfy(
                            option -> assertThat(option.filter().status()).isEqualTo("OPEN"));
                });
        understands("việc quá hạn trong workspace", "due=OVERDUE");
        sample.scope = Sample.SHOP;
        assertThat(ask("việc quá hạn trong cả workspace")).isInstanceOf(Interpretation.Unknown.class);
        understands("việc quá hạn trong board này", "due=OVERDUE");
    }

    @Test
    void findsASprintByItsOwnName() {
        sample.sprint("Tích hợp thanh toán", Sample.SHOP, "COMPLETED", "2026-11-01", "2026-11-14");
        sample.sprint("Sprint 12 - Beta", Sample.SHOP, "PLANNED", "2027-02-01", "2027-02-14");
        understands("việc trong Tích hợp thanh toán", "sprint=Tích hợp thanh toán");
        understands("việc trong sprint 12", "sprint=Sprint 12 - Beta");
        understands("việc trong sprint 12 - beta", "sprint=Sprint 12 - Beta");
    }

    @Test
    void anEmptyProjectStillHasAnswers() {
        var empty = Sample.empty().facts();
        assertThat(QuestionRules.interpret("việc quá hạn", null, empty))
                .isEqualTo(new Interpretation.Filtered(filter("due=OVERDUE"), List.of()));
        assertThat(QuestionRules.interpret("việc VNPay", null, empty)).isEqualTo(new Interpretation.Unknown("VNPay"));
        assertThat(QuestionRules.interpret("việc sprint này", null, empty)).isEqualTo(NO_SPRINT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"việc ", "của ", "chờ a ", "con ", "PR | ", "đang bị ", "\"", "the con ", "t-1 ", "bảo ",
        "🙂 ", "cho tôi ", "trong ", "sprint ", "về "})
    void longInputIsReadQuickly(String word) {
        String question = word.repeat(500 / word.length());
        assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> QuestionRules.interpret(question, filter("due=OVERDUE"), sample.facts()));
    }

    @Test
    void aFinishedTaskIsNeverDue() {
        assertThat(ask("việc đã xong mà quá hạn")).isInstanceOf(Interpretation.Unknown.class);
        followUp("Thế còn việc quá hạn?", filter("status=DONE"), "due=OVERDUE", "due", "status");
        followUp("Thế còn việc quá hạn?", filter("assignee=Thu Hà, completed=LAST_7_DAYS"),
                "assignee=Thu Hà, due=OVERDUE", "completed", "due");
        followUp("Thế còn việc xong tuần này?", filter("due=OVERDUE"), "completed=LAST_7_DAYS", "completed", "due");
    }

    @Test
    void whatSomebodyDoesTodayIsNotWhatIsDueToday() {
        understands("Quốc Bảo đang làm gì hôm nay?", "assignee=Quốc Bảo, status=IN_PROGRESS");
        understands("Việc đang làm phải xong hôm nay", "status=IN_PROGRESS, due=TODAY");
        understands("Việc đang làm hết hạn hôm nay", "status=IN_PROGRESS, due=TODAY");
    }

    @Test
    void judgesTheSprintThatIsNamed() {
        sample.scope = null;
        sample.sprint("Hạ tầng 1", Sample.INFRA, "ACTIVE", "2026-12-21", "2027-01-02");
        assertThat(ask("sprint 4 có kịp không")).isEqualTo(new Interpretation.Judgement(List.of(Sample.SPRINT_4)));
    }

    @Test
    void aLongQuestionInALargeProjectIsReadQuickly() {
        for (int i = 0; i < 2_000; i++) {
            sample.task("T-" + (1_000 + i), "Đồng bộ dữ liệu khách hàng từ hệ thống cũ sang hệ thống mới lần thứ " + i,
                    null, "TODO", "LOW", null, null, 1);
        }
        String question = "đồng bộ dữ liệu khách hàng ".repeat(18);
        org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofSeconds(2), () -> ask(question));
    }
}
