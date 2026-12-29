package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class BoardLabelRateLimiterTest {

    @Test
    void separateReadAndWriteBudgetsLimitEachActorIndependently() {
        BoardLabelRateLimiter limiter = new BoardLabelRateLimiter(2, 60, 1, 60);
        UUID firstActor = UUID.randomUUID();
        UUID secondActor = UUID.randomUUID();

        limiter.checkRead(firstActor);
        limiter.checkRead(firstActor);
        limiter.checkWrite(firstActor);
        assertThatThrownBy(() -> limiter.checkWrite(firstActor))
                .isInstanceOf(BoardApiException.class)
                .satisfies(error -> {
                    BoardApiException rateLimit = (BoardApiException) error;
                    assertThat(rateLimit.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(rateLimit.retryAfterSeconds()).isPositive();
                });

        limiter.checkWrite(secondActor);
        limiter.checkRead(secondActor);
    }

    @Test
    void rejectsInvalidConfiguration() {
        assertThatThrownBy(() -> new BoardLabelRateLimiter(0, 60, 1, 60))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BoardLabelRateLimiter(1, 0, 1, 60))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BoardLabelRateLimiter(1, 60, 0, 60))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BoardLabelRateLimiter(1, 60, 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}