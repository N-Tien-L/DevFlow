package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppTransport.Failure;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GitHubAppTransportTest {
    @Test
    @SuppressWarnings("unchecked")
    void readsRetryAfterAndPrimaryResetAndFallsBackToOneMinute() {
        var client = mock(HttpClient.class);
        var transport = new GitHubAppTransport(client, new ObjectMapper());
        var now = java.time.Instant.now();
        for (var headers : List.of(
                java.util.Map.of("Retry-After", List.of("120")),
                java.util.Map.of("X-RateLimit-Remaining", List.of("0"), "X-RateLimit-Reset", List.of(Long.toString(now.plusSeconds(180).getEpochSecond()))),
                java.util.Map.<String, List<String>>of())) {
            HttpResponse<byte[]> response = mock(HttpResponse.class);
            when(response.statusCode()).thenReturn(headers.containsKey("X-RateLimit-Remaining") ? 403 : 429);
            when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(headers, (name, value) -> true));
            when(client.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                    .thenReturn(CompletableFuture.completedFuture(response));
            assertThatThrownBy(() -> transport.exchange("/repos/acme/dev/pulls/5", "fixture", null, Duration.ofSeconds(1)))
                    .isInstanceOfSatisfying(ProviderFailure.class, failure -> {
                        assertThat(failure.category()).isEqualTo(Failure.QUOTA);
                        if (headers.containsKey("X-RateLimit-Reset")) {
                            assertThat(failure.retryAt()).isEqualTo(java.time.Instant.ofEpochSecond(now.plusSeconds(180).getEpochSecond()));
                        } else {
                            int seconds = headers.isEmpty() ? 60 : 120;
                            assertThat(failure.retryAt()).isBetween(now.plusSeconds(seconds), java.time.Instant.now().plusSeconds(seconds));
                        }
                    });
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void distinguishesHeaderlessSecondaryLimitFromPermissionDenial() {
        var client = mock(HttpClient.class);
        var transport = new GitHubAppTransport(client, new ObjectMapper());
        HttpResponse<byte[]> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(403);
        when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of(), (name, value) -> true));
        when(client.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenReturn(CompletableFuture.completedFuture(response));
        when(response.body()).thenReturn(
                "{\"message\":\"You have exceeded a secondary rate limit.\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "{\"message\":\"Resource not accessible by integration\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThatThrownBy(() -> transport.exchange("/repos/acme/dev/pulls/5", "fixture", null, Duration.ofSeconds(1)))
                .isInstanceOfSatisfying(ProviderFailure.class, failure -> {
                    assertThat(failure.category()).isEqualTo(Failure.QUOTA);
                    assertThat(failure.retryAt()).isAfter(java.time.Instant.now().plusSeconds(59));
                });
        assertThatThrownBy(() -> transport.exchange("/repos/acme/dev/pulls/5", "fixture", null, Duration.ofSeconds(1)))
                .isInstanceOfSatisfying(ProviderFailure.class, failure ->
                        assertThat(failure.category()).isEqualTo(Failure.REJECTED));
    }

    @Test
    void deadlineCancelsStalledExchangeAndUsesOnlyTheFixedGitHubHost() {
        HttpClient client = mock(HttpClient.class);
        var response = new CompletableFuture<HttpResponse<byte[]>>();
        when(client.sendAsync(any(HttpRequest.class), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenReturn(response);
        var transport = new GitHubAppTransport(client, new ObjectMapper());
        assertThatThrownBy(() -> transport.exchange("/repos/acme/dev/pulls/5", "fixture", null, Duration.ofMillis(10)))
                .isInstanceOfSatisfying(ProviderFailure.class, failure ->
                        assertThat(failure.category()).isEqualTo(Failure.TRANSIENT));
        assertThat(response).isCancelled();
        var sent = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client).sendAsync(sent.capture(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
        assertThat(sent.getValue().uri().toString()).isEqualTo("https://api.github.com/repos/acme/dev/pulls/5");
        assertThat(sent.getValue().method()).isEqualTo("GET");
        assertThat(sent.getValue().timeout()).contains(Duration.ofMillis(10));
    }

    @Test
    void stopsAndRejectsTheResponseWhenTheBodyCrossesOneMiB() {
        var body = new GitHubAppTransport.LimitedBody();
        var subscription = mock(Flow.Subscription.class);
        body.onSubscribe(subscription);
        body.onNext(List.of(ByteBuffer.allocate(1024 * 1024)));
        assertThat(body.getBody().toCompletableFuture()).isNotDone();
        body.onNext(List.of(ByteBuffer.allocate(1)));
        verify(subscription).cancel();
        assertThatThrownBy(() -> body.getBody().toCompletableFuture().join())
                .hasCauseInstanceOf(ProviderFailure.class);
    }
}
