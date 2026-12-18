package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.internal.ChatIntentClassifier.ChatIntent;
import java.time.Duration;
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
            "Hi - break down the signup flow"
    })
    void explicitDecompositionImperativesClassifyAsTaskBreakdown(String message) {
        assertThat(ChatIntentClassifier.classify(message)).isEqualTo(ChatIntent.TASK_BREAKDOWN);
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
        long start = System.nanoTime();
        for (int round = 0; round < 50; round++) {
            for (String input : adversarial) {
                assertThat(ChatIntentClassifier.classify(input)).isNotNull();
            }
        }
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(elapsed).isLessThan(Duration.ofSeconds(2));
        assertThat(ChatIntentClassifier.classify("hi, " + "!".repeat(1_996))).isEqualTo(ChatIntent.GREETING);
        assertThat(ChatIntentClassifier.classify("!".repeat(1_999) + "a")).isEqualTo(ChatIntent.PROJECT_QA);
        assertThat(ChatIntentClassifier.classify("split-".repeat(333))).isEqualTo(ChatIntent.PROJECT_QA);
        assertThat(ChatIntentClassifier.classify("turn ".repeat(400))).isEqualTo(ChatIntent.PROJECT_QA);

        long largeStart = System.nanoTime();
        assertThat(ChatIntentClassifier.classify("!".repeat(100_000) + "a")).isEqualTo(ChatIntent.PROJECT_QA);
        assertThat(Duration.ofNanos(System.nanoTime() - largeStart)).isLessThan(Duration.ofMillis(500));
    }
}
