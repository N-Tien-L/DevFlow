package io.devflow.auth.internal.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import io.devflow.auth.internal.support.AuthMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.SocketTimeoutException;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** GitHub OAuth calls against a stub server (T-049). */
@org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
class GitHubOAuthClientTest {

    private static final String TOKEN_URL = "https://github.test/login/oauth/access_token";
    private static final String API = "https://api.github.test";
    private static final String REDIRECT = "http://localhost:5173/api/v1/auth/oauth/github/callback";

    private GitHubOAuthProperties properties;
    private MockRestServiceServer server;
    private CircuitBreaker circuitBreaker;
    private GitHubOAuthClient client;

    @BeforeEach
    void setUp() {
        properties = new GitHubOAuthProperties();
        properties.setEnabled(true);
        properties.setClientId("client-id");
        properties.setClientSecret("client-secret");
        properties.setTokenUrl(TOKEN_URL);
        properties.setApiBaseUrl(API);
        circuitBreaker = CircuitBreaker.of("github-oauth", CircuitBreakerConfig.custom()
                .slidingWindowSize(2).minimumNumberOfCalls(2).failureRateThreshold(50)
                .ignoreExceptions(GitHubOAuthClient.CodeRejectedException.class)
                .build());
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new GitHubOAuthClient(properties, new AuthMetrics(new org.springframework.beans.factory.support
                .StaticListableBeanFactory().getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class)),
                builder.build(), circuitBreaker);
    }

    private void expectToken() {
        server.expect(once(), requestTo(TOKEN_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of(
                        "client_id", "client-id", "client_secret", "client-secret", "code", "the-code",
                        "redirect_uri", REDIRECT, "code_verifier", "the-verifier")))
                .andRespond(withSuccess("{\"access_token\":\"gho_secret\",\"token_type\":\"bearer\"}",
                        MediaType.APPLICATION_JSON));
    }

    private void expectUser(String json) {
        server.expect(once(), requestTo(API + "/user"))
                .andExpect(header("Authorization", "Bearer gho_secret"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void expectEmails(String json) {
        server.expect(once(), requestTo(API + "/user/emails"))
                .andExpect(header("Authorization", "Bearer gho_secret"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    @Test
    @DisplayName("Exchanges the code with the PKCE verifier and keeps only verified emails, primary first choice")
    void happyPath() {
        expectToken();
        expectUser("{\"id\":4242,\"login\":\"octo-cat\",\"name\":\"Octo Cat\","
                + "\"avatar_url\":\"https://avatars.githubusercontent.com/u/4242\"}");
        expectEmails("[{\"email\":\"Old@Example.test\",\"verified\":true,\"primary\":false},"
                + "{\"email\":\"Work@Example.TEST\",\"verified\":true,\"primary\":true},"
                + "{\"email\":\"unverified@example.test\",\"verified\":false,\"primary\":false},"
                + "{\"email\":\"4242+octo-cat@users.noreply.github.com\",\"verified\":true,\"primary\":false}]");

        GitHubProfile profile = client.authenticate("the-code", "the-verifier", REDIRECT);

        server.verify();
        assertThat(profile.id()).isEqualTo(4242L);
        assertThat(profile.login()).isEqualTo("octo-cat");
        assertThat(profile.name()).isEqualTo("Octo Cat");
        assertThat(profile.verifiedEmails()).containsExactly("old@example.test", "work@example.test");
        assertThat(profile.primaryVerifiedEmail()).isEqualTo("work@example.test");
        assertThat(profile.toString()).doesNotContain("example.test").doesNotContain("octo");
    }

    @Test
    @DisplayName("Falls back to the first verified email when the primary is unverified; none gives null")
    void primarySelection() {
        expectToken();
        expectUser("{\"id\":1,\"login\":\"a\"}");
        expectEmails("[{\"email\":\"p@example.test\",\"verified\":false,\"primary\":true},"
                + "{\"email\":\"v@example.test\",\"verified\":true,\"primary\":false}]");

        assertThat(client.authenticate("the-code", "the-verifier", REDIRECT).primaryVerifiedEmail())
                .isEqualTo("v@example.test");

        server.reset();
        expectToken();
        expectUser("{\"id\":1,\"login\":\"a\"}");
        expectEmails("[{\"email\":\"p@example.test\",\"verified\":false,\"primary\":true}]");

        GitHubProfile none = client.authenticate("the-code", "the-verifier", REDIRECT);
        assertThat(none.verifiedEmails()).isEmpty();
        assertThat(none.primaryVerifiedEmail()).isNull();
    }

    @Test
    @DisplayName("A non-positive or non-numeric id is rejected as a provider failure")
    void rejectsBadId() {
        expectToken();
        expectUser("{\"id\":0,\"login\":\"a\"}");

        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);

        server.reset();
        expectToken();
        expectUser("{\"id\":\"42\",\"login\":\"a\"}");
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
    }

    @Test
    @DisplayName("A response over 64 KiB is rejected")
    void rejectsOversizedResponse() {
        expectToken();
        String huge = "{\"id\":1,\"login\":\"a\",\"bio\":\"" + "x".repeat(GitHubOAuthClient.MAX_RESPONSE_BYTES) + "\"}";
        expectUser(huge);

        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
    }

    @Test
    @DisplayName("A refused code maps to state invalid and does not count against the circuit")
    void refusedCode() {
        server.expect(once(), requestTo(TOKEN_URL)).andRespond(withSuccess(
                "{\"error\":\"bad_verification_code\"}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(GitHubOAuthClient.CodeRejectedException.class)
                .extracting(e -> ((OAuthFailure) e).getCode()).isEqualTo(OAuthFailure.STATE_INVALID);
        assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    @DisplayName("A timeout on the exchange is unavailable and the exchange is not retried")
    void timeoutNoRetry() {
        server.expect(once(), requestTo(TOKEN_URL)).andRespond(withException(new SocketTimeoutException("slow")));

        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
        server.verify();
    }

    @Test
    @DisplayName("Only JSON true counts as verified or primary; a non-string login or token is rejected")
    void strictJsonTypes() {
        expectToken();
        expectUser("{\"id\":42,\"login\":\"octo\"}");
        expectEmails("[{\"email\":\"s@example.test\",\"verified\":\"true\",\"primary\":true},"
                + "{\"email\":\"n@example.test\",\"verified\":1,\"primary\":true},"
                + "{\"email\":\"ok@example.test\",\"verified\":true,\"primary\":\"true\"}]");
        GitHubProfile profile = client.authenticate("the-code", "the-verifier", REDIRECT);
        assertThat(profile.verifiedEmails()).containsExactly("ok@example.test");
        assertThat(profile.primaryVerifiedEmail()).isEqualTo("ok@example.test");

        server.reset();
        expectToken();
        expectUser("{\"id\":42,\"login\":12345}");
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);

        server.reset();
        server.expect(once(), requestTo(TOKEN_URL)).andRespond(withSuccess(
                "{\"access_token\":12345}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
    }

    @Test
    @DisplayName("A redirect is not followed and not parsed as success")
    void redirectIsAFailure() {
        server.expect(once(), requestTo(TOKEN_URL)).andRespond(withStatus(HttpStatus.FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"access_token\":\"gho_secret\",\"token_type\":\"bearer\"}"));
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);

        server.reset();
        expectToken();
        server.expect(once(), requestTo(API + "/user")).andRespond(withStatus(HttpStatus.MOVED_PERMANENTLY)
                .contentType(MediaType.APPLICATION_JSON).body("{\"id\":42,\"login\":\"octo\"}"));
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
    }

    @Test
    @DisplayName("Failure logs never carry the code, verifier, client secret or GitHub token")
    void failuresLogNoSecrets(org.springframework.boot.test.system.CapturedOutput output) {
        server.expect(once(), requestTo(TOKEN_URL)).andRespond(withServerError()
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"the-code the-verifier client-secret gho_secret\"}"));
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);

        server.reset();
        expectToken();
        server.expect(once(), requestTo(API + "/user"))
                .andRespond(withException(new SocketTimeoutException("read timed out gho_secret")));
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);

        server.reset();
        expectToken();
        server.expect(once(), requestTo(API + "/user"))
                .andRespond(withSuccess("{not json gho_secret", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);

        assertThat(output.getAll()).doesNotContain("the-code").doesNotContain("the-verifier")
                .doesNotContain("client-secret").doesNotContain("gho_secret");
    }

    @Test
    @DisplayName("HTTP 5xx is unavailable")
    void serverError() {
        server.expect(once(), requestTo(TOKEN_URL)).andRespond(withServerError());

        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
        server.verify();
    }

    @Test
    @DisplayName("An open circuit fails fast without calling GitHub")
    void openCircuitFailsFast() {
        circuitBreaker.transitionToOpenState();

        assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
        server.verify(); // no request expected, none made
    }

    @Test
    @DisplayName("Repeated failures open the circuit")
    void failuresOpenTheCircuit() {
        server.expect(org.springframework.test.web.client.ExpectedCount.twice(), requestTo(TOKEN_URL))
                .andRespond(withServerError());

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> client.authenticate("the-code", "the-verifier", REDIRECT))
                    .isInstanceOf(OAuthProviderUnavailableException.class);
        }

        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    @DisplayName("Metrics helper is usable with a mock (no NPE on latency)")
    void latencyRecordedWithMockMetrics() {
        GitHubOAuthClient withMock = new GitHubOAuthClient(properties, mock(AuthMetrics.class),
                RestClient.builder().build(), circuitBreaker);
        circuitBreaker.transitionToOpenState();
        assertThatThrownBy(() -> withMock.authenticate("c", "v", REDIRECT))
                .isInstanceOf(OAuthProviderUnavailableException.class);
    }
}
