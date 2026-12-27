package io.devflow.ai.internal.llm;

import java.io.UncheckedIOException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiCallBudgetTest {

    private static final Duration CALL = Duration.ofSeconds(20);

    @Test
    void takesNoMoreThanItsCalls() {
        try (var budget = AiCallBudget.open(2, Instant.now().plusSeconds(60), CALL)) {
            AiCallBudget.acquire();
            AiCallBudget.acquire();

            assertThatThrownBy(AiCallBudget::acquire).isInstanceOf(AiCallBudget.Exhausted.class);
        }
    }

    @Test
    void startsNoCallThatCouldEndAfterTheDeadline() {
        try (var budget = AiCallBudget.open(2, Instant.now().plusSeconds(19), CALL)) {
            assertThatThrownBy(AiCallBudget::acquire).isInstanceOf(AiCallBudget.Exhausted.class);
            assertThat(AiCallBudget.permitsRetryAfter(new IllegalStateException())).isFalse();
        }
    }

    @Test
    void aRequestTimeoutEndsTheBudgetAndAConnectTimeoutDoesNot() {
        try (var budget = AiCallBudget.open(2, Instant.now().plusSeconds(60), CALL)) {
            AiCallBudget.acquire();
            assertThat(AiCallBudget.permitsRetryAfter(
                    new UncheckedIOException(new HttpConnectTimeoutException("no connection")))).isTrue();

            assertThat(AiCallBudget.permitsRetryAfter(
                    new UncheckedIOException(new HttpTimeoutException("no answer")))).isFalse();
            assertThatThrownBy(AiCallBudget::acquire).isInstanceOf(AiCallBudget.Exhausted.class);
        }
    }

    @Test
    void withoutAnOpenBudgetNothingIsLimited() {
        for (int call = 0; call < 10; call++) {
            AiCallBudget.acquire();
        }
        assertThat(AiCallBudget.permitsRetryAfter(new UncheckedIOException(new HttpTimeoutException("late"))))
                .isTrue();
    }
}
