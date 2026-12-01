package io.devflow.auth.internal.oauth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.InputSanitizer;
import io.devflow.auth.internal.support.LogMasking;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * The three GitHub calls of one OAuth callback (T-049, design D1): exchange the code (with the PKCE verifier) for
 * an access token, read {@code /user} and read {@code /user/emails}. The access token stays in this method's
 * scope and is discarded when it returns.
 *
 * <p>Resilience: 2 s connect and 5 s read timeouts, every response capped at 64 KiB and strictly parsed, and the
 * {@code github-oauth} circuit breaker. Nothing is retried: the code is single use, and the user can simply click
 * again. Any failure becomes {@link OAuthProviderUnavailableException}, except a code GitHub refuses (expired,
 * already used, wrong verifier), which is the caller's fault and does not count against the circuit.
 */
@Component
public class GitHubOAuthClient {

    static final String RESILIENCE_NAME = "github-oauth";
    static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_EMAILS = 100;
    private static final int MAX_EMAIL_LENGTH = 254;
    private static final Pattern LOGIN = Pattern.compile("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$");
    private static final Pattern SIMPLE_EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private static final Logger log = LoggerFactory.getLogger(GitHubOAuthClient.class);

    private final GitHubOAuthProperties properties;
    private final AuthMetrics metrics;
    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired
    public GitHubOAuthClient(GitHubOAuthProperties properties, AuthMetrics metrics, RestClient.Builder builder,
                             ObjectProvider<CircuitBreakerRegistry> registry) {
        this(properties, metrics, builder.requestFactory(requestFactory(properties)).build(),
                registry.getIfAvailable(CircuitBreakerRegistry::ofDefaults).circuitBreaker(RESILIENCE_NAME));
    }

    GitHubOAuthClient(GitHubOAuthProperties properties, AuthMetrics metrics, RestClient restClient,
                      CircuitBreaker circuitBreaker) {
        this.properties = properties;
        this.metrics = metrics;
        this.restClient = restClient;
        this.circuitBreaker = circuitBreaker;
    }

    private static JdkClientHttpRequestFactory requestFactory(GitHubOAuthProperties properties) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        factory.setReadTimeout(properties.getReadTimeout());
        return factory;
    }

    /**
     * Completes the GitHub side of a callback.
     *
     * @throws CodeRejectedException             GitHub refused the code or verifier
     * @throws OAuthProviderUnavailableException GitHub unreachable, erroring, malformed, or circuit open
     */
    public GitHubProfile authenticate(String code, String codeVerifier, String redirectUri) {
        long started = System.nanoTime();
        try {
            return circuitBreaker.executeSupplier(() -> fetch(code, codeVerifier, redirectUri));
        } catch (CodeRejectedException | OAuthProviderUnavailableException expected) {
            throw expected;
        } catch (CallNotPermittedException open) {
            log.warn("GitHub OAuth circuit is open; failing fast");
            throw new OAuthProviderUnavailableException();
        } catch (RuntimeException failure) {
            log.warn("GitHub OAuth call failed: {}", LogMasking.describeFailure(failure));
            throw new OAuthProviderUnavailableException();
        } finally {
            metrics.githubOAuthLatency(System.nanoTime() - started);
        }
    }

    private GitHubProfile fetch(String code, String codeVerifier, String redirectUri) {
        String accessToken = exchangeCode(code, codeVerifier, redirectUri);
        JsonNode user = get("/user", accessToken);
        UserFields fields = parseUser(user);
        JsonNode emails = get("/user/emails", accessToken);
        return toProfile(fields, emails);
    }

    private String exchangeCode(String code, String codeVerifier, String redirectUri) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", properties.getClientId());
        form.add("client_secret", properties.getClientSecret());
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        form.add("code_verifier", codeVerifier);

        JsonNode body = restClient.post()
                .uri(properties.getTokenUrl())
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .accept(MediaType.APPLICATION_JSON)
                .body(form)
                .exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new InvalidResponseException("token endpoint answered " + response.getStatusCode());
                    }
                    return readCapped(response.getBody());
                });

        // GitHub reports a bad, expired or reused code as HTTP 200 with an "error" field.
        if (body.hasNonNull("error")) {
            String error = body.path("error").asText("");
            // Expired, reused or forged code, or a verifier that does not match: the user's flow, not an outage.
            if ("bad_verification_code".equals(error)) {
                throw new CodeRejectedException();
            }
            throw new InvalidResponseException("token endpoint error " + safeEnum(error));
        }
        String token = body.path("access_token").isTextual() ? body.path("access_token").asText() : "";
        if (token.isEmpty() || token.length() > 1024) {
            throw new InvalidResponseException("token endpoint returned no usable access token");
        }
        return token;
    }

    private JsonNode get(String path, String accessToken) {
        return restClient.get()
                .uri(properties.getApiBaseUrl() + path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .header(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new InvalidResponseException(path + " answered " + response.getStatusCode());
                    }
                    return readCapped(response.getBody());
                });
    }

    private JsonNode readCapped(InputStream body) throws IOException {
        byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (bytes.length > MAX_RESPONSE_BYTES) {
            throw new InvalidResponseException("response larger than " + MAX_RESPONSE_BYTES + " bytes");
        }
        JsonNode node = objectMapper.readTree(bytes);
        if (node == null || node.isMissingNode()) {
            throw new InvalidResponseException("empty response");
        }
        return node;
    }

    private record UserFields(long id, String login, String name, String avatarUrl) {
    }

    private UserFields parseUser(JsonNode user) {
        JsonNode idNode = user.path("id");
        if (!idNode.isIntegralNumber() || !idNode.canConvertToLong() || idNode.asLong() <= 0) {
            throw new InvalidResponseException("/user id is not a positive integer");
        }
        String login = user.path("login").isTextual() ? user.path("login").asText() : "";
        if (!LOGIN.matcher(login).matches()) {
            throw new InvalidResponseException("/user login is malformed");
        }
        String name = user.path("name").isTextual() ? user.path("name").asText() : null;
        String avatar = user.path("avatar_url").isTextual() ? user.path("avatar_url").asText() : null;
        if (avatar != null && (avatar.length() > 512 || !avatar.startsWith("https://"))) {
            avatar = null;
        }
        return new UserFields(idNode.asLong(), login, name, avatar);
    }

    private GitHubProfile toProfile(UserFields user, JsonNode emails) {
        if (!emails.isArray() || emails.size() > MAX_EMAILS) {
            throw new InvalidResponseException("/user/emails is not a bounded array");
        }
        List<String> verified = new ArrayList<>();
        String primary = null;
        for (JsonNode entry : emails) {
            // Strict booleans: only a JSON true counts ("true" or 1 would otherwise be coerced by asBoolean).
            if (!isTrue(entry.path("verified")) || !entry.path("email").isTextual()) {
                continue;
            }
            String email = InputSanitizer.normalizeEmail(entry.path("email").asText());
            if (email.length() > MAX_EMAIL_LENGTH || !SIMPLE_EMAIL.matcher(email).matches()
                    // GitHub's no-reply relay is verified but is not a mailbox anyone can be invited at.
                    || email.endsWith("@users.noreply.github.com")) {
                continue;
            }
            if (!verified.contains(email)) {
                verified.add(email);
            }
            if (primary == null && isTrue(entry.path("primary"))) {
                primary = email;
            }
        }
        if (primary == null && !verified.isEmpty()) {
            primary = verified.get(0);
        }
        return new GitHubProfile(user.id(), user.login(), user.name(), user.avatarUrl(), verified, primary);
    }

    private static boolean isTrue(JsonNode node) {
        return node.isBoolean() && node.booleanValue();
    }

    private static String safeEnum(String value) {
        return value.matches("^[a-z_]{1,64}$") ? value : "unknown";
    }

    /** GitHub refused the authorization code or PKCE verifier. Ignored by the circuit breaker. */
    public static class CodeRejectedException extends OAuthFailure {
        public CodeRejectedException() {
            super(STATE_INVALID, "state_invalid");
        }
    }

    /** A malformed, oversized or erroring GitHub answer; counted as a provider failure. */
    static class InvalidResponseException extends RuntimeException {
        InvalidResponseException(String message) {
            super(message);
        }
    }
}
