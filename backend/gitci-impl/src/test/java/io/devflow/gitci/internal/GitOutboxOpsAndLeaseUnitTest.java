package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class GitOutboxOpsAndLeaseUnitTest {

    @Test
    void validatesLeaseBudgetAndRetentionOrderingAtStartup() {
        // Valid default configuration: 10 * 6s = 60s <= 120s, alert 1d < retention 30d.
        GitDomainEventOutbox.validateConfiguration(10, 120, 7, 1, 30);
        GitDomainEventOutbox.validateConfiguration(1, 6, 1, 1, 2);

        // Old buggy budget (50 rows * 6s = 300s > 60s lease) MUST fail fast!
        assertThatThrownBy(() -> GitDomainEventOutbox.validateConfiguration(50, 60, 7, 1, 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("leaseSeconds");

        assertThatThrownBy(() -> GitDomainEventOutbox.validateConfiguration(0, 120, 7, 1, 30))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GitDomainEventOutbox.validateConfiguration(51, 600, 7, 1, 30))
                .isInstanceOf(IllegalArgumentException.class);

        // Retention must strictly exceed alert threshold so operators get alerted before deletion.
        assertThatThrownBy(() -> GitDomainEventOutbox.validateConfiguration(10, 120, 7, 7, 7))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("failedRetentionDays");
        assertThatThrownBy(() -> GitDomainEventOutbox.validateConfiguration(10, 120, 7, 10, 5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesOpsFiltersPaginationAndLimits() {
        GitOutboxOpsService.validatePage(0, 20);
        assertThat(GitOutboxOpsService.normalizeEventType(null)).isNull();
        assertThat(GitOutboxOpsService.normalizeEventType("  ")).isNull();
        assertThat(GitOutboxOpsService.normalizeEventType("git.commit_linked")).isEqualTo("git.commit_linked");
        assertThat(GitOutboxOpsService.resolveRequeueLimit(null)).isEqualTo(25);
        assertThat(GitOutboxOpsService.resolveRequeueLimit(100)).isEqualTo(100);

        assertThatThrownBy(() -> GitOutboxOpsService.validatePage(-1, 20))
                .isInstanceOf(GitCiReadException.class)
                .satisfies(e -> assertThat(((GitCiReadException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> GitOutboxOpsService.validatePage(0, 51))
                .isInstanceOf(GitCiReadException.class);
        assertThatThrownBy(() -> GitOutboxOpsService.normalizeEventType("task.created"))
                .isInstanceOf(GitCiReadException.class)
                .satisfies(e -> assertThat(((GitCiReadException) e).code()).isEqualTo("VALIDATION_FAILED"));
        assertThatThrownBy(() -> GitOutboxOpsService.resolveRequeueLimit(0))
                .isInstanceOf(GitCiReadException.class);
        assertThatThrownBy(() -> GitOutboxOpsService.resolveRequeueLimit(101))
                .isInstanceOf(GitCiReadException.class);
    }

    @Test
    void opsRateLimiterEnforcesPerActorBucketsWithRetryAfter() {
        GitOutboxOpsRateLimiter limiter = new GitOutboxOpsRateLimiter(2, 60);
        UUID adminA = UUID.randomUUID();
        UUID adminB = UUID.randomUUID();

        limiter.check(adminA);
        limiter.check(adminA);
        assertThatThrownBy(() -> limiter.check(adminA))
                .isInstanceOf(GitCiReadException.class)
                .satisfies(ex -> {
                    GitCiReadException err = (GitCiReadException) ex;
                    assertThat(err.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(err.code()).isEqualTo("RATE_LIMIT_EXCEEDED");
                    assertThat(err.retryAfterSeconds()).isNotNull().isGreaterThanOrEqualTo(1L);
                });

        limiter.check(adminB);
    }
}
