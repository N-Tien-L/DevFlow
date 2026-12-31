package io.devflow.gitci.internal;

import static io.devflow.gitci.api.TaskPullRequestDetailsResponse.Availability.AVAILABLE;
import static io.devflow.gitci.api.TaskPullRequestDetailsResponse.Availability.UNAVAILABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.gitci.internal.GitHubAppInstallationTokens.Scope;
import io.devflow.gitci.internal.GitHubAppTransport.Failure;
import io.devflow.gitci.internal.GitHubAppTransport.ProviderFailure;
import io.devflow.gitci.internal.GitHubAppTransport.Reply;
import io.devflow.gitci.internal.GitHubPullRequestAppProperties.Binding;
import io.devflow.gitci.internal.TaskPullRequestService.RepositoryPullRequest;
import io.devflow.testsupport.SharedPostgresDatabase;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.security.KeyPairGenerator;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false"
})
class GitHubAppReadPostgresIntegrationTest extends SharedPostgresDatabase {
    private static final Database DB = newPostgresDatabase();
    private static final String REPO_URL = "https://github.com/owner/project";
    private static final String SHA = "a".repeat(40);
    private static final String APP_TOKEN = "signed-fixture-read";
    private static final String MANUAL_TOKEN = "manual-fixture-read";

    @Autowired JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();
    private UUID workspace;
    private UUID repository;
    private GitHubAppInstallationTokens tokens;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.datasource.driver-class-name", DB::getDriverClassName);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @BeforeEach
    void seed() throws Exception {
        jdbc.update("DELETE FROM repositories");
        workspace = UUID.randomUUID();
        repository = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,board_id,provider,remote_repo_id,name,repository_url,
                    connection_mode,installation_id,app_access,binding_revision)
                VALUES (?,?,?,'GITHUB','123','project',?,'APP',701,'ACTIVE',1)
                """, repository, workspace, UUID.randomUUID(), REPO_URL);
        var key = KeyPairGenerator.getInstance("RSA").generateKeyPair().getPrivate();
        tokens = new GitHubAppInstallationTokens("17", key, Clock.systemUTC(), json);
    }

    @Test
    void prReadsCurrentAppBindingWithOnlyPullRequestsPermissionAndPreservesManualChecks() {
        var calls = new ArrayList<String>();
        var bindings = bindings((path, credential, body, timeout) -> {
            calls.add(path);
            if (body != null) {
                if (path.contains("/701/")) {
                    assertScope(body, "{\"pull_requests\":\"read\"}");
                    return token(APP_TOKEN);
                }
                assertThat(path).isEqualTo("/app/installations/909/access_tokens");
                assertScope(body, "{\"checks\":\"read\",\"pull_requests\":\"read\"}");
                return token(MANUAL_TOKEN);
            }
            if (path.contains("/reviews?")) return reply("[]");
            if (path.contains("check-runs")) {
                assertThat(credential).isEqualTo(MANUAL_TOKEN);
                return reply("{\"total_count\":0,\"check_runs\":[]}");
            }
            return reply("""
                    {"number":5,"base":{"repo":{"id":123}},"head":{"sha":"%s","repo":{"id":123}},
                     "requested_reviewers":[]}
                    """.formatted(SHA));
        });
        var reader = new GitHubPullRequestReader(prProperties(), bindings, new SimpleMeterRegistry());
        var target = new RepositoryPullRequest(repository, "123", REPO_URL, 5, 1);

        var result = reader.read(workspace, UUID.randomUUID(), UUID.randomUUID(), target);
        assertThat(result.reviewAvailability()).isEqualTo(AVAILABLE);
        assertThat(result.checksAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(result.headSha()).isEqualTo(SHA);
        assertThat(reader.read(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), target)
                .reviewAvailability()).isEqualTo(UNAVAILABLE);
        assertThat(calls).containsExactly("/app/installations/701/access_tokens", "/repos/owner/project/pulls/5",
                "/repos/owner/project/pulls/5/reviews?per_page=100&page=1");

        jdbc.update("""
                UPDATE repositories SET connection_mode='MANUAL', installation_id=NULL, app_access=NULL,
                    webhook_secret_ref='test:manual', binding_revision=2 WHERE id=?
                """, repository);
        assertPrDenied(reader, target);
        var manual = new RepositoryPullRequest(repository, "123", REPO_URL, 5, 2);
        assertThat(reader.read(workspace, UUID.randomUUID(), UUID.randomUUID(), manual).checksAvailability())
                .isEqualTo(AVAILABLE);
        assertThat(calls).contains("/app/installations/909/access_tokens");
    }

    @Test
    void deniesPrReadWhenBindingChangesDuringMintOrAppIsUnavailable() {
        var calls = new ArrayList<String>();
        var bindings = bindings((path, credential, body, timeout) -> {
            calls.add(path);
            assertThat(path).isEqualTo("/app/installations/701/access_tokens");
            if (calls.size() == 1) {
                jdbc.update("UPDATE repositories SET app_access='SUSPENDED',binding_revision=2 WHERE id=?", repository);
                return token(APP_TOKEN);
            }
            throw new ProviderFailure(Failure.TRANSIENT);
        });
        var reader = new GitHubPullRequestReader(prProperties(), bindings, new SimpleMeterRegistry());
        var target = new RepositoryPullRequest(repository, "123", REPO_URL, 5, 1);

        assertPrDenied(reader, target);
        assertPrDenied(reader, target);
        assertThat(calls).hasSize(1);
        jdbc.update("UPDATE repositories SET app_access='ACTIVE',binding_revision=3 WHERE id=?", repository);
        assertPrDenied(reader, new RepositoryPullRequest(repository, "123", REPO_URL, 5, 3));
        assertThat(calls).hasSize(2);
    }

    @Test
    void resolvesActionsScopeFromCurrentDatabaseBindingAndRejectsStaleOrRemovedAccess() {
        var bindings = bindings((path, credential, body, timeout) -> {
            throw new AssertionError("No provider call needed to resolve the binding");
        });
        var observed = bindings.resolve(workspace, repository, "123", REPO_URL, 1);
        var key = bindings.appKey(observed, Scope.ACTIONS);
        assertThat(key.binding()).isEqualTo(new Binding(123, 701));
        assertThat(key.scope()).isEqualTo(Scope.ACTIONS);
        assertThat(key.revision()).isEqualTo(1);

        jdbc.update("UPDATE repositories SET app_access='REMOVED',binding_revision=2 WHERE id=?", repository);
        assertThatThrownBy(() -> bindings.requireCurrent(observed))
                .isInstanceOfSatisfying(ProviderFailure.class,
                        failure -> assertThat(failure.category()).isEqualTo(Failure.BINDING_CHANGED));
        var removed = bindings.resolve(workspace, repository, "123", REPO_URL, 2);
        assertThatThrownBy(() -> bindings.appKey(removed, Scope.ACTIONS))
                .isInstanceOfSatisfying(ProviderFailure.class,
                        failure -> assertThat(failure.category()).isEqualTo(Failure.REJECTED));
    }

    private void assertScope(String body, String permissions) throws java.io.IOException {
        var scope = json.readTree(body);
        assertThat(scope.path("repository_ids")).isEqualTo(json.readTree("[123]"));
        assertThat(scope.path("permissions")).isEqualTo(json.readTree(permissions));
        assertThat(scope.size()).isEqualTo(2);
    }

    private void assertPrDenied(GitHubPullRequestReader reader, RepositoryPullRequest target) {
        var response = reader.read(workspace, UUID.randomUUID(), UUID.randomUUID(), target);
        assertThat(response.headSha()).isNull();
        assertThat(response.reviewAvailability()).isEqualTo(UNAVAILABLE);
    }

    private GitHubReadBindings bindings(GitHubAppTransport.Exchange exchange) {
        return new GitHubReadBindings(jdbc, tokens, true, exchange);
    }

    private GitHubPullRequestAppProperties prProperties() {
        var settings = new GitHubPullRequestAppProperties();
        settings.setEnabled(true);
        settings.setBindings(Map.of(repository, new Binding(123, 909)));
        return settings;
    }

    private Reply reply(String body) throws java.io.IOException {
        return new Reply(json.readTree(body), false);
    }

    private Reply token(String value) {
        var result = json.createObjectNode().put("token", value)
                .put("expires_at", Instant.now().plusSeconds(3600).toString());
        result.putObject("permissions").put("pull_requests", "read");
        result.putArray("repositories").addObject().put("id", 123);
        return new Reply(result, false);
    }
}
