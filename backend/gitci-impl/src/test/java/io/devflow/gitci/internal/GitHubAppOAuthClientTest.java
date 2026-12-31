package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;

class GitHubAppOAuthClientTest {
    private final HttpClient http = mock(HttpClient.class);
    private final GitHubAppOAuthClient client = new GitHubAppOAuthClient(new GitHubAppOAuthConfig(
            true, "https://example.org", "test-app", "example-id", "synthetic+credential",
            "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="), http);

    @SuppressWarnings("unchecked")
    private void respond(int status, String body) {
        HttpResponse<byte[]> reply = mock(HttpResponse.class);
        when(reply.statusCode()).thenReturn(status);
        when(reply.headers()).thenReturn(HttpHeaders.of(Map.of("Retry-After", List.of("37")), (k,v) -> true));
        when(reply.body()).thenReturn(body.getBytes(StandardCharsets.UTF_8));
        when(http.sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any()))
                .thenReturn(CompletableFuture.completedFuture(reply));
    }

    @Test
    void postsOnceToFixedEndpointWithPkceAndDropsRefreshToken() {
        respond(200, """
                {"access_token":"ghu_synthetic","refresh_token":"never-return","token_type":"bearer","expires_in":28800}
                """);
        assertThat(client.exchange("abc+123", "proof")).isEqualTo("ghu_synthetic");
        var sent = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(sent.capture(), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
        HttpRequest request = sent.getValue();
        assertThat(request.uri().toString()).isEqualTo("https://github.com/login/oauth/access_token");
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.timeout()).contains(Duration.ofSeconds(5));
        StringBuilder form = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer item) { form.append(StandardCharsets.UTF_8.decode(item)); }
            public void onError(Throwable failure) { throw new AssertionError(failure); }
            public void onComplete() {}
        });
        assertThat(form.toString()).contains("code=abc%2B123", "code_verifier=proof",
                "client_secret=synthetic%2Bcredential",
                "redirect_uri=https%3A%2F%2Fexample.org%2Fapi%2Fv1%2Fgitci%2Fgithub-app%2Fcallback");
    }

    @Test
    void refusesRedirectsOversizeDuplicateAndMalformedReplies() {
        for (String body : List.of("{", "x".repeat(32769),
                "{\"access_token\":\"ghu_first\",\"access_token\":\"ghu_second\",\"token_type\":\"bearer\"}")) {
            respond(200, body);
            assertThatThrownBy(() -> client.exchange("sensitive", "private"))
                    .hasMessage("GITHUB_APP_RESPONSE_INVALID").hasNoCause();
        }
        respond(302, "private");
        assertThatThrownBy(() -> client.exchange("sensitive", "private"))
                .hasMessage("GITHUB_APP_RESPONSE_INVALID").hasNoCause();
    }

    @Test
    void throttlingIsBoundedAndNeverReplaysTheExchange() {
        respond(429, "sensitive provider error");
        assertThatThrownBy(() -> client.exchange("one-shot", "proof"))
                .isInstanceOfSatisfying(GitHubAppOAuthService.Failure.class, ex -> {
                    assertThat(ex.status).isEqualTo(429);
                    assertThat(ex.retry).isEqualTo(37);
                    assertThat(ex.getMessage()).isEqualTo("GITHUB_APP_RATE_LIMITED");
                });
        verify(http).sendAsync(any(HttpRequest.class), ArgumentMatchers.<HttpResponse.BodyHandler<byte[]>>any());
    }
}
