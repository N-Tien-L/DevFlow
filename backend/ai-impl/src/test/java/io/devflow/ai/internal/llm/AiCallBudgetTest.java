package io.devflow.ai.internal.llm;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CancellationException;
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
    void onlyAFailureThatProvesNothingIsRunningAllowsAnotherCall() {
        for (var failure : List.of(new UncheckedIOException(new ConnectException("refused")),
                new ProviderResponseErrorHandler.TransientProviderException(503))) {
            try (var budget = AiCallBudget.open(2, Instant.now().plusSeconds(60), CALL)) {
                assertThat(AiCallBudget.permitsRetryAfter(failure)).as(failure.toString()).isTrue();
            }
        }
        // A read timeout after the headers closes the stream and says no more than this.
        for (var failure : List.of(new UncheckedIOException(new IOException("closed")), new CancellationException(),
                new ProviderResponseErrorHandler.TransientProviderException(504))) {
            try (var budget = AiCallBudget.open(2, Instant.now().plusSeconds(60), CALL)) {
                assertThat(AiCallBudget.permitsRetryAfter(failure)).as(failure.toString()).isFalse();
            }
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
