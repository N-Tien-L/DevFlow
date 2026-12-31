package io.devflow.gitci.internal;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppOAuthService.Failure;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** One exchange only. A lost response requires fresh user authorization. */
@Component
class GitHubAppOAuthClient implements AutoCloseable {
    private final GitHubAppOAuthConfig config;
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8).maxStringLength(8192).build())
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final CircuitBreaker breaker = CircuitBreaker.of("github-app-oauth", CircuitBreakerConfig.custom()
            .slidingWindowSize(10).minimumNumberOfCalls(5).permittedNumberOfCallsInHalfOpenState(1)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .ignoreException(e -> e instanceof Failure f && f.status == 400).build());

    @Autowired
    GitHubAppOAuthClient(GitHubAppOAuthConfig config) {
        this(config, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build());
    }

    GitHubAppOAuthClient(GitHubAppOAuthConfig config, HttpClient http) {
        this.config = config;
        this.http = http;
    }

    String exchange(String code, String verifier) {
        try {
            return breaker.executeSupplier(() -> request(code, verifier));
        } catch (Failure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            throw new Failure(503, "GITHUB_APP_UNAVAILABLE", 30);
        }
    }

    private String request(String code, String verifier) {
        String form = "client_id=" + encode(config.clientId) + "&client_secret=" + encode(config.clientSecret)
                + "&redirect_uri=" + encode(config.callback()) + "&code=" + encode(code)
                + "&code_verifier=" + encode(verifier);
        var request = HttpRequest.newBuilder(URI.create("https://github.com/login/oauth/access_token"))
                .timeout(Duration.ofSeconds(5)).header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        var pending = http.sendAsync(request, info -> new GitHubAppTransport.LimitedBody());
        try {
            var response = pending.get(5, TimeUnit.SECONDS);
            int status = response.statusCode();
            if (status == 429 || (status == 403 && response.headers().firstValue("Retry-After").isPresent())) {
                int wait = response.headers().firstValue("Retry-After").filter(s -> s.matches("[0-9]{1,6}"))
                        .map(Integer::parseInt).orElse(60);
                throw new Failure(429, "GITHUB_APP_RATE_LIMITED", Math.clamp(wait, 1, 3600));
            }
            if (status >= 500) throw new Failure(503, "GITHUB_APP_UNAVAILABLE", 30);
            if (status == 400 || status == 401 || status == 403) throw Failure.invalid();
            if (status != 200 || response.body().length > 32768) throw invalidResponse();
            var node = json.readTree(response.body());
            if (node == null || !node.isObject()) throw invalidResponse();
            if (node.has("error")) throw Failure.invalid();
            String token = node.path("access_token").textValue();
            if (token == null || !token.matches("[a-zA-Z0-9._~-]{8,4096}")
                    || !"bearer".equalsIgnoreCase(node.path("token_type").textValue())
                    || (node.has("expires_in") && node.path("expires_in").asLong(0) < 600)) {
                throw invalidResponse();
            }
            return token;
        } catch (Failure failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Failure(503, "GITHUB_APP_UNAVAILABLE", 30);
        } catch (java.io.IOException invalid) {
            throw invalidResponse();
        } catch (Exception unavailable) {
            throw new Failure(503, "GITHUB_APP_UNAVAILABLE", 30);
        } finally {
            if (!pending.isDone()) pending.cancel(true);
        }
    }

    private static Failure invalidResponse() { return new Failure(502, "GITHUB_APP_RESPONSE_INVALID", 0); }
    static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    @Override public void close() { http.close(); }
}
