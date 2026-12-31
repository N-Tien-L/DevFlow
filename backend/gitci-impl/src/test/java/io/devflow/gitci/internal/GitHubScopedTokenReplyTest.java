package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.CacheKey;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.Scope;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.GitHubPullRequestAppProperties.Binding;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

class GitHubScopedTokenReplyTest {
    @ParameterizedTest(name = "{0}")
    @CsvFileSource(resources = "/gitci/read-token-replies.csv", delimiter = '|')
    void onlyCachesMatchingInstallationResponses(String name, Scope scope, boolean accepted, String response)
            throws Exception {
        var json = new ObjectMapper();
        var reply = new Reply(json.readTree(response), false);
        var clock = Clock.fixed(Instant.parse("2026-12-20T00:00:00Z"), ZoneOffset.UTC);
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        var tokens = new GitHubAppInstallationTokens("15", key.getPrivate(), clock, json);
        var cache = new CacheKey(UUID.randomUUID(), UUID.randomUUID(), 1, new Binding(202, 101), scope);
        var calls = new AtomicInteger();
        GitHubAppInstallationTokens.Mint mint = (path, jwt, body) -> {
            calls.incrementAndGet();
            assertThat(path).isEqualTo("/app/installations/101/access_tokens");
            String permission = scope == Scope.ACTIONS ? "actions" : "pull_requests";
            assertThat(body).contains("\"repository_ids\":[202]", "\"permissions\":{\"" + permission + "\":\"read\"}");
            return reply;
        };
        for (int attempt = 0; attempt < 2; attempt++) {
            if (accepted) {
                assertThat(tokens.token(cache, mint, () -> 1_000_000_000L, () -> {}))
                        .isEqualTo(reply.payload().path("token").textValue());
            } else {
                assertThatThrownBy(() -> tokens.token(cache, mint, () -> 1_000_000_000L, () -> {}))
                        .isInstanceOf(ProviderFailure.class).hasMessage("INVALID");
            }
        }
        assertThat(calls).hasValue(accepted ? 1 : 2);
    }
}
