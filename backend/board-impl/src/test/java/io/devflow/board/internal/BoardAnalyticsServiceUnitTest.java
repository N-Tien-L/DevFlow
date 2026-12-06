package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.mockito.Mockito;

class BoardAnalyticsServiceUnitTest {

    @Test
    void validatesWindowDaysBounds() {
        BoardAnalyticsService.validateWindowDays(7);
        BoardAnalyticsService.validateWindowDays(14);
        BoardAnalyticsService.validateWindowDays(90);

        assertThatThrownBy(() -> BoardAnalyticsService.validateWindowDays(6))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException api = (BoardApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.code()).isEqualTo("INVALID_WINDOW_DAYS");
                });

        assertThatThrownBy(() -> BoardAnalyticsService.validateWindowDays(91))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_WINDOW_DAYS"));
    }

    @Test
    void validatesPaginationBounds() {
        BoardAnalyticsService.validatePage(0, 1);
        BoardAnalyticsService.validatePage(0, 50);
        BoardAnalyticsService.validatePage(10_000, 20);

        assertThatThrownBy(() -> BoardAnalyticsService.validatePage(-1, 20))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_PAGE"));
        assertThatThrownBy(() -> BoardAnalyticsService.validatePage(0, 0))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_PAGE"));
        assertThatThrownBy(() -> BoardAnalyticsService.validatePage(0, 51))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_PAGE"));
        assertThatThrownBy(() -> BoardAnalyticsService.validatePage(10_001, 20))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_PAGE"));
    }

    @Test
    void computesCompletionPercentAndTaskLabelsAccurately() {
        assertThat(BoardAnalyticsService.computeCompletionPercent(0, 0)).isZero();
        assertThat(BoardAnalyticsService.computeCompletionPercent(1, 3)).isEqualTo(33);
        assertThat(BoardAnalyticsService.computeCompletionPercent(2, 3)).isEqualTo(67);
        assertThat(BoardAnalyticsService.computeCompletionPercent(5, 5)).isEqualTo(100);

        assertThat(BoardAnalyticsService.formatTaskLabel(12, "Ship board progress")).isEqualTo("T-012 · Ship board progress");
        assertThat(BoardAnalyticsService.formatTaskLabel(12, "   ")).isEqualTo("T-012");
        assertThat(BoardAnalyticsService.formatTaskLabel(null, "Draft task")).isEqualTo("Draft task");
        assertThat(BoardAnalyticsService.formatTaskLabel(null, "  ")).isNull();
    }

    @Test
    void parsesChangedFieldsSafelyWithFallback() {
        BoardAnalyticsService service = new BoardAnalyticsService(
                Mockito.mock(JdbcTemplate.class),
                Mockito.mock(AuthenticatedActorProvider.class),
                Mockito.mock(WorkspaceMembershipPermissionService.class),
                new BoardAnalyticsRateLimiter(120, 60),
                new ObjectMapper(),
                new SimpleMeterRegistry(),
                Mockito.mock(PlatformTransactionManager.class));

        assertThat(service.parseChangedFields("[\"title\",\"priority\"]")).containsExactly("title", "priority");
        assertThat(service.parseChangedFields("")).isEmpty();
        assertThat(service.parseChangedFields(null)).isEmpty();
        assertThat(service.parseChangedFields("not-valid-json")).isEmpty();
    }

    @Test
    void analyticsRateLimiterEnforcesPerActorBucketsWithRetryAfter() {
        BoardAnalyticsRateLimiter limiter = new BoardAnalyticsRateLimiter(2, 60);
        UUID actorA = UUID.randomUUID();
        UUID actorB = UUID.randomUUID();

        limiter.check(actorA);
        limiter.check(actorA);
        assertThatThrownBy(() -> limiter.check(actorA))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException api = (BoardApiException) ex;
                    assertThat(api.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(api.code()).isEqualTo("RATE_LIMIT_EXCEEDED");
                    assertThat(api.retryAfterSeconds()).isNotNull().isGreaterThanOrEqualTo(1L);
                });

        // Actor B has an isolated bucket and still succeeds.
        limiter.check(actorB);
    }
}
