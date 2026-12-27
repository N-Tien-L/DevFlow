package io.devflow.gitci.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.transaction.support.TransactionSynchronizationManager;

public final class SplitGitHubChecksStub {
    private SplitGitHubChecksStub() {}

    public static Object reader(UUID repositoryId, AtomicInteger calls) throws Exception {
        var settings = new GitHubPullRequestAppProperties();
        settings.setEnabled(true);
        settings.setBindings(Map.of(repositoryId, new GitHubPullRequestAppProperties.Binding(81, 909)));
        var json = new ObjectMapper();
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
        var tokens = new GitHubAppInstallationTokens("17", key, Clock.systemUTC(), json);
        return new GitHubPullRequestReader(settings, tokens, (path, credential, body, timeout) -> {
            calls.incrementAndGet();
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                throw new AssertionError("GitHub called with a local transaction open");
            }
            if (timeout.isNegative() || timeout.isZero() || timeout.toSeconds() > 8) {
                throw new AssertionError("GitHub request did not receive a bounded timeout");
            }
            String response;
            if (body != null) {
                response = """
                        {"token":"stub-installation","expires_at":"%s"}
                        """.formatted(Instant.now().plusSeconds(300));
            } else if (path.contains("/reviews?")) {
                response = "[]";
            } else if (path.contains("/check-runs?")) {
                response = "{\"total_count\":0,\"check_runs\":[]}";
            } else {
                response = """
                        {"number":5,"base":{"repo":{"id":81}},
                         "head":{"sha":"0123456789abcdef0123456789abcdef01234567","repo":{"id":81}},
                         "requested_reviewers":[]}
                        """;
            }
            return new GitHubAppTransport.Reply(json.readTree(response), false);
        }, new SimpleMeterRegistry());
    }
}
