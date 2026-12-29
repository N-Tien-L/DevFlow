package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.internal.ChatIntentClassifier.ChatIntent;
import io.devflow.ai.internal.support.CpuTime;
import java.text.Normalizer;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("T-082: ChatIntentClassifier EN/VI routing and linear-time safety")
class ChatIntentClassifierTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "hi",
            "Hi!",
            "hello",
            "HELLO...",
            "hey",
            "hi there",
            "hello there!",
            "hey there~",
            "hi everyone",
            "hello bot",
            "hello, devflow!",
            "hi ai",
            "good morning",
            "Good afternoon!",
            "good evening",
            "greetings",
            "  Hello   there!  ",
            "xin chào",
            "Xin chào!",
            "xin chao",
            "chào",
            "chao",
            "chào bạn",
            "chao ban",
            "chào bot",
            "chao bot",
            "chào ai",
            "chào devflow",
            "chào mọi người",
            "chào buổi sáng",
            "chao buoi sang",
            "chào buổi chiều",
            "chao buoi chieu!",
            "chào buổi tối",
            "chao buoi toi",
            "Xin chào, bạn!"
    })
    void standaloneGreetingsClassifyAsGreeting(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.GREETING);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Xin chào, còn bao nhiêu task?",
            "Hello, how many subtasks are left?",
            "Hello, how many tasks are left?",
            "Hi! List my subtasks",
            "Chào bạn, liệt kê các subtask của tôi",
            "Hello, there! What is the breakdown of overdue tasks?",
            "Hello - how many subtasks are open?",
            "How many subtasks are left?",
            "List my subtasks",
            "Show task breakdown by status",
            "What is the breakdown of overdue tasks?",
            "Count open subtasks",
            "How do I count subtasks?",
            "Còn bao nhiêu subtask chưa xong?",
            "Còn mấy task chưa xong?",
            "Liệt kê các subtask của tôi",
            "Trạng thái các subtask thế nào?",
            "Dự án còn bao nhiêu công việc chưa hoàn thành?",
            "Những công việc nào đang quá hạn?",
            "subtask",
            "breakdown",
            "task breakdown by status",
            "breaking down in production",
            "Why is the service breaking down in production?",
            "The build keeps breaking down",
            "Split-screen layout bug is overdue",
            "How many tasks were split last week?",
            "Did anyone create subtasks for login?",
            "Did Bob create tasks for auth?",
            "Has Alice split checkout?",
            "Has Alice split checkout into 3 subtasks?",
            "Have we created subtasks?",
            "Have you created subtasks?",
            "Does Charlie have subtasks?",
            "Checkout has been split",
            "Checkout has been split into 4 subtasks",
            "The task was split yesterday",
            "This task is already split",
            "Alice already split checkout",
            "The task got split",
            "Hello list my tasks that split the API",
            "Hi show task breakdown by status",
            "Hey how many subtasks are left?",
            "Xin chào còn bao nhiêu task?",
            "Xin chào liệt kê các subtask của tôi",
            "Xin chao bao nhieu task chua xong?",
            "Hello did Bob create tasks for auth?",
            "Hi has Alice split checkout?",
            "Ai đã tạo task này?",
            "Những task nào đã được chia?",
            "Can you show me the task breakdown?",
            "Give me a breakdown of overdue tasks",
            "Tell me about the subtasks",
            "hi, ban user",
            "hello-world",
            "Ai tạo task VNPay?",
            "Cho hỏi ai tạo task VNPay vậy?",
            "cho hoi ai tao task VNPay vay?",
            "Có nên tách task T-017 không?",
            "Nhóm tạo task mới nào trong tuần này?",
            "Quốc Bảo tạo task nào hôm qua?",
            "Ai lên kế hoạch cho tính năng hoàn tiền?",
            "Đã lên kế hoạch cho tính năng hoàn tiền chưa?",
            "Lên kế hoạch tính năng hoàn tiền xong chưa?",
            "Lên kế hoạch cho sprint này",
            "Kế hoạch sprint này là gì?",
            "What is the plan for this sprint?",
            "Plan for this sprint?",
            "Help me plan the week",
            "Lập danh sách công việc quá hạn",
            "Lập danh sách công việc của Minh Anh",
            "Phân công của Minh Anh thế nào?",
            "???",
            "..."
    })
    void informationalQueriesAndGreetingPrefixedQuestionsClassifyAsProjectQa(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.PROJECT_QA);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Break down this task into subtasks",
            "Break down OAuth login into subtasks",
            "Can you break down the login feature?",
            "Could you help me split this requirement?",
            "How can I break down the checkout feature?",
            "May I break down this task?",
            "Please breakdown this task",
            "Split checkout into 4 subtasks",
            "Split up the payment epic",
            "Decompose user authentication",
            "Subdivide this story",
            "Create 5 subtasks for checkout",
            "Create subtasks for onboarding",
            "Generate tasks for the mobile release",
            "Propose a task breakdown for billing",
            "Suggest a breakdown for SSO",
            "Draft 3 sub-tasks for notifications",
            "Make 4 tasks for the API migration",
            "Turn this requirement into 4 tasks",
            "Turn this requirement into 4 subtasks",
            "Convert checkout flow into subtasks",
            "Breaking down this task into 3 parts",
            "Breaking down into subtasks",
            "Hello, break down OAuth login into subtasks",
            "Hello how can I break down this task?",
            "Hi break down OAuth login into subtasks",
            "Xin chào hãy chia task cho tính năng thanh toán",
            "Gợi ý chia nhỏ tính năng thanh toán trực tuyến",
            "hãy chia task cho tính năng thanh toán VNPay",
            "chia nhỏ tính năng đăng nhập",
            "chia nho tinh nang dang nhap",
            "chia nhiệm vụ cho sprint",
            "chia công việc thanh toán",
            "tạo các subtask cho login",
            "tao 4 sub-task cho OAuth",
            "tạo task cho API mới",
            "phân rã tính năng này",
            "phan ra cong viec",
            "gợi ý chia task cho module báo cáo",
            "gợi ý tạo task cho release",
            "gợi ý task cho sprint tới",
            "goi y sub-task cho auth",
            "đề xuất các subtask cho checkout",
            "de xuat task cho billing",
            "Xin chào! Hãy chia task cho tính năng thanh toán",
            "Hi - break down the signup flow",
            "Phân task: thêm chức năng hoàn tiền cho đơn hàng",
            "phan task them chuc nang hoan tien",
            "Lên task cho tính năng đăng nhập Google",
            "Bạn có thể lên task cho tính năng đăng nhập Google được không?",
            "giup toi len ke hoach lam tinh nang hoan tien",
            "Lập kế hoạch cho tính năng hoàn tiền",
            "Lập danh sách công việc để làm chức năng hoàn tiền",
            "Lập danh sách công việc cho tính năng hoàn tiền",
            "Tạo cho tôi vài task để làm trang quản trị",
            "Viết các đầu việc cho chức năng đánh giá sản phẩm",
            "Tách yêu cầu này thành các việc nhỏ: gửi email nhắc giỏ hàng",
            "Plan the work for a refund feature",
            "Help me plan Google login"
    })
    void explicitDecompositionImperativesClassifyAsTaskBreakdown(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.TASK_BREAKDOWN);
    }

    /** The 36 deliberately hard messages of the audit of 29 December 2026. 16 were right then. */
    @Test
    void readsMostOfTheHardMessagesAndNeverTakesAQuestionForABreakdown() {
        Map<ChatIntent, List<String>> labelled = Map.of(
                ChatIntent.TASK_BREAKDOWN, List.of(
                        "Phân task: thêm chức năng hoàn tiền", "Lên task cho tính năng đăng nhập Google",
                        "Lập danh sách công việc để làm chức năng hoàn tiền", "Chia task thêm chức năng hoàn tiền",
                        "Chia nhỏ công việc: thêm chức năng hoàn tiền", "Phân rã yêu cầu thanh toán VNPay",
                        "Giúp tôi lên kế hoạch làm tính năng hoàn tiền", "Tính năng hoàn tiền thì cần làm những gì?",
                        "Tôi muốn làm chức năng tích điểm, bắt đầu từ đâu?",
                        "Tạo cho tôi vài task để làm trang quản trị", "Break down the refund feature",
                        "Plan the work for a refund feature", "What tasks do we need for a refund feature?",
                        "Help me plan Google login", "Tách yêu cầu này thành các việc nhỏ: gửi email nhắc giỏ hàng",
                        "Viết các đầu việc cho chức năng đánh giá sản phẩm"),
                ChatIntent.PROJECT_QA, List.of(
                        "Việc nào đang quá hạn?", "Minh Anh đang làm gì?", "Task nào vừa được chia nhỏ hôm qua?",
                        "Ai tạo task VNPay?", "Cho hỏi ai tạo task VNPay vậy?", "Hôm nay nên làm gì?",
                        "Có nên tách task T-017 không?", "Nhóm tạo task mới nào trong tuần này?",
                        "Có bao nhiêu việc chưa xong?", "Did we split the checkout task?",
                        "Tuần này đã tạo task gì mới?", "Sprint này còn gì?", "Tóm tắt tiến độ",
                        "Which tasks are blocked?"),
                ChatIntent.GREETING, List.of("Chào bạn", "hello", "alo", "Chào em, em làm được gì?", "Cảm ơn nhé",
                        "Bạn làm được gì?"));

        int right = 0;
        for (var entry : labelled.entrySet()) {
            for (String message : entry.getValue()) {
                ChatIntent read = ChatIntentClassifier.classify(message);
                right += read == entry.getKey() ? 1 : 0;
                assertThat(entry.getKey() == ChatIntent.PROJECT_QA && read != ChatIntent.PROJECT_QA)
                        .as(message).isFalse();
            }
        }
        assertThat(right).isGreaterThanOrEqualTo(28);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Nam có tạo thêm task không?", "Nam có tạo cho em vài task không?",
            "Hôm qua Nam tạo thêm công việc cho sprint này chưa?", "Lên kế hoạch kiểm thử do ai làm?",
            "Lên kế hoạch demo đến đâu rồi?", "Lên kế hoạch release khi nào xong?", "Lên task VNPay bị chặn không?",
            "Lên kế hoạch demo xong chưa vậy?", "Lên kế hoạch demo có bị trễ không vậy?", "Phân task VNPay cho ai?",
            "Tôi cần viết task nào trước?", "Viết task API ai phụ trách?", "Ai viết task API?",
            "Ai chia nhỏ task thanh toán?", "Ai tạo task cho tôi?", "Help me plan what to do today",
            "Help me plan my work for this week"})
    void aQuestionAboutExistingWorkIsNoBreakdown(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.PROJECT_QA);
        assertThat(ChatIntentClassifier.classify(stripAccents(message))).isEqualTo(ChatIntent.PROJECT_QA);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "AI tạo task giúp tôi cho tính năng login", "AI chia nhỏ tính năng thanh toán giúp mình",
            "AI lên kế hoạch làm tính năng hoàn tiền giúp mình", "AI tạo cho tôi vài task để làm trang quản trị",
            "Phân task đăng nhập giúp tôi được không?", "Phân task đăng nhập giúp tôi được không ạ?",
            "Bạn có thể lên kế hoạch cho tính năng đăng nhập không?",
            "Bạn có thể tạo giúp mình task cho login không?", "Tạo thêm 3 task cho tính năng login",
            "Lên task cho module AI"})
    void aFavourAskedOfTheAssistantIsABreakdown(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.TASK_BREAKDOWN);
        assertThat(ChatIntentClassifier.classify(stripAccents(message))).isEqualTo(ChatIntent.TASK_BREAKDOWN);
    }

    private static String stripAccents(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").replace('đ', 'd')
                .replace('Đ', 'D');
    }

    @Test
    void readsAMessageOfMaximumLengthInUnderFiftyMilliseconds() {
        for (String input : List.of("giup toi ".repeat(222), "tach " + "x ".repeat(997), "nhom " + "a ".repeat(997),
                "len ke hoach " + "chua ".repeat(397), "ai tao " + "cho toi ".repeat(249) + "?",
                "len task " + "duoc khong ".repeat(181), "len task " + "khong vay ".repeat(199), "phan task " + "nao ".repeat(497), "please ".repeat(285))) {
            Duration elapsed = CpuTime.least(() -> assertThat(ChatIntentClassifier.classify(input)).isNotNull());
            assertThat(elapsed).as(input.substring(0, 12)).isLessThan(Duration.ofMillis(50));
        }
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   ", "\t\n"})
    void nullOrBlankDefaultsToProjectQa(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.PROJECT_QA);
    }

    @Test
    void handlesAdversarialMaxLengthInputsInLinearTime() {
        String[] adversarial = {
                "a".repeat(2_000),
                "turn " + "x ".repeat(995) + "into",
                "turn ".repeat(400),
                "hi, " + "!".repeat(1_996),
                "!".repeat(1_999) + "a",
                "please ".repeat(280) + "show subtasks",
                "split-".repeat(333),
                "\u0301".repeat(2_000)
        };
        Duration elapsed = CpuTime.least(() -> {
            for (int round = 0; round < 50; round++) {
                for (String input : adversarial) {
                    assertThat(ChatIntentClassifier.classify(input)).isNotNull();
                }
            }
        });
        assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
        assertThat(ChatIntentClassifier.classify("hi, " + "!".repeat(1_996))).isEqualTo(ChatIntent.GREETING);
        assertThat(ChatIntentClassifier.classify("!".repeat(1_999) + "a")).isEqualTo(ChatIntent.PROJECT_QA);
        assertThat(ChatIntentClassifier.classify("split-".repeat(333))).isEqualTo(ChatIntent.PROJECT_QA);
        assertThat(ChatIntentClassifier.classify("turn ".repeat(400))).isEqualTo(ChatIntent.PROJECT_QA);

        Duration large = CpuTime.least(() -> assertThat(ChatIntentClassifier.classify("!".repeat(100_000) + "a"))
                .isEqualTo(ChatIntent.PROJECT_QA));
        assertThat(large).isLessThan(Duration.ofMillis(500));
    }
}
