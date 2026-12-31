package io.devflow.gitci.internal;

import static io.devflow.gitci.internal.GitHubAppTransport.Failure.TRANSIENT;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** A positive webhook is only a hint. Check current access outside the mutation transaction. */
@Component
class GitHubAppLifecycleAccess {
    private static final long CALL_BUDGET = Duration.ofSeconds(3).toNanos();

    private final GitHubAppInstallationTokens tokens;
    private final GitHubAppTransport transport;
    private final Semaphore slots = new Semaphore(4);
    private final CircuitBreaker breaker = CircuitBreaker.of("github-app-lifecycle", CircuitBreakerConfig.custom()
            .slidingWindowSize(20).minimumNumberOfCalls(8).failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .ignoreException(ex -> !(ex instanceof ProviderFailure failure) || failure.category() != TRANSIENT)
            .build());

    GitHubAppLifecycleAccess(GitHubAppOAuthConfig config, GitHubPullRequestAppProperties signing,
                             ObjectMapper json, @Value("${devflow.gitci.github-app.app-id:0}") long appId) {
        boolean configured = config.enabled && signing.isEnabled() && Long.toString(appId).equals(signing.getAppId());
        this.tokens = configured ? GitHubAppInstallationTokens.configured(signing, json) : null;
        this.transport = configured ? new GitHubAppTransport(json) : null;
    }

    boolean verifyRepository(long installation, long repository, long deadline) {
        return repositoryAccess(installation, repository, deadline) == RepositoryAccess.PRESENT;
    }

    boolean verifyRepositoryAbsent(long installation, long repository, long deadline) {
        return repositoryAccess(installation, repository, deadline) == RepositoryAccess.ABSENT;
    }

    private RepositoryAccess repositoryAccess(long installation, long repository, long deadline) {
        long budget = Math.min(CALL_BUDGET, deadline - System.nanoTime());
        if (tokens == null || budget <= 0 || !slots.tryAcquire()) return RepositoryAccess.UNKNOWN;
        try {
            var result = breaker.executeSupplier(() -> tokens.verifyRepositoryAccess(installation, repository,
                    (path, jwt, scope) -> transport.exchange(path, jwt, scope, Duration.ofNanos(budget))));
            return switch (result) {
                case PRESENT -> RepositoryAccess.PRESENT;
                case ABSENT -> RepositoryAccess.ABSENT;
                case UNKNOWN -> RepositoryAccess.UNKNOWN;
            };
        } catch (ProviderFailure ex) {
            return RepositoryAccess.UNKNOWN;
        } catch (CallNotPermittedException ex) {
            return RepositoryAccess.UNKNOWN;
        } finally {
            slots.release();
        }
    }

    private enum RepositoryAccess {
        PRESENT, ABSENT, UNKNOWN
    }

    @PreDestroy
    void close() {
        if (transport != null) transport.close();
    }
}
