package io.devflow.ai.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.ai.internal.security.LanguageDetector.Language;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("LanguageDetector: English vs Vietnamese detection")
class LanguageDetectorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "Hello",
            "Hello, how many subtasks are left?",
            "List all overdue tasks",
            "Break down checkout into 4 subtasks",
            "Show task breakdown by status",
            "Please summarize today's board progress",
            "Fix them",
            "Delete them",
            "Release day?",
            "Deploy day checklist",
            "Rate limit cap?"
    })
    void detectsEnglishQueries(String text) {
        assertThat(LanguageDetector.detect(text)).isEqualTo(Language.EN);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Xin chào",
            "Xin chào, còn bao nhiêu task?",
            "Còn bao nhiêu subtask chưa xong?",
            "Gợi ý chia nhỏ tính năng thanh toán trực tuyến",
            "Tôi muốn biết tiến độ dự án hôm nay",
            "Ai đang phụ trách task quá hạn?",
            "Xin cha\u0300o ba\u0323n",
            "co\u0300n bao nhie\u0302u vie\u0323c",
            "ít task",
            "đỏ",
            "mẹ",
            "tờ"
    })
    void detectsAccentedVietnameseIncludingNfd(String text) {
        assertThat(LanguageDetector.detect(text)).isEqualTo(Language.VI);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "xin chao",
            "chao ban",
            "con bao nhieu task chua xong?",
            "goi y chia nho tinh nang thanh toan",
            "hay chia task cho tinh nang thanh toan",
            "ai dang phu trach cong viec qua han",
            "them task moi",
            "cap nhat task"
    })
    void detectsUnambiguousUnaccentedVietnamesePhrases(String text) {
        assertThat(LanguageDetector.detect(text)).isEqualTo(Language.VI);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "How many tasks does Nguyễn Văn An have?",
            "What is Trần Minh Tuấn working on?",
            "List overdue tasks assigned to Phạm Thị Hoa",
            "Who is Nguyễn Thảo?"
    })
    void keepsEnglishQueriesWithVietnameseProperNamesAsEnglish(String text) {
        assertThat(LanguageDetector.detect(text)).isEqualTo(Language.EN);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   \t\n  ",
            "12345",
            "?!?",
            "API CI/CD T-082",
            "hello xin"
    })
    void defaultsNullBlankNeutralAndTiedInputsToEnglish(String text) {
        assertThat(LanguageDetector.detect(text)).isEqualTo(Language.EN);
    }

    @Test
    void detectsVietnameseEvenWithMixedEnglishTechnicalTerms() {
        assertThat(LanguageDetector.detect("Hãy chia task cho tính năng OAuth2 login trên board"))
                .isEqualTo(Language.VI);
    }
}
