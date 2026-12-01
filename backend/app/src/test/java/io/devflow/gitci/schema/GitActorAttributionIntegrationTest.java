package io.devflow.gitci.schema;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.DevFlowEvent;
import io.devflow.common.event.GitPrMergedEvent;
import io.devflow.common.event.GitPrOpenedEvent;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * T-049 D8 end to end on PostgreSQL: signed webhook, durable outbox, publish-time actor resolution through the real
 * AuthApi, and the events a consumer would receive.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "devflow.gitci.outbox.worker-enabled=false", "devflow.board.git.auto-transition-enabled=false"})
class GitActorAttributionIntegrationTest {
    static final UUID REPO = UUID.fromString("c199e15a-7a6a-4e56-bc4b-625f47645777");
    static final String KEY = "test-only-t049-secret-0123456789-abcdef";
    static final long AUTHOR_GH = 1_000_001L, MERGER_GH = 2_000_002L, OUTSIDER_GH = 3_000_003L, STRANGER_GH = 4_000_004L;
    static final Set<String> PUBLIC_FIELDS = Set.of("taskId", "prUrl", "repo", "actorId", "occurredAt", "eventId", "repositoryId", "workspaceId");
    @Container static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("postgres:17-alpine");
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired Probe probe;
    @Autowired io.devflow.gitci.internal.GitDomainEventOutbox outbox;
    @Autowired io.micrometer.core.instrument.MeterRegistry metrics;
    @Autowired ObjectMapper mapper;
    @Autowired org.springframework.context.ApplicationContext context;
    final ObjectMapper json = new ObjectMapper();
    final HttpClient client = HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).build();
    UUID workspace, author, merger, outsider, task;

    @DynamicPropertySource static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        r.add("spring.flyway.enabled", () -> "true");
        r.add("devflow.gitci.github-webhook.enabled", () -> "true");
        String prefix = "devflow.gitci.github-webhook.bindings[" + REPO + "].";
        r.add(prefix + "reference", () -> "test:t049"); r.add(prefix + "current", () -> KEY);
    }

    @TestConfiguration static class Config { @Bean Probe probe() { return new Probe(); } }
    static class Probe {
        final List<DevFlowEvent> received = new CopyOnWriteArrayList<>();
        @EventListener public void observe(DevFlowEvent event) {
            if (event instanceof GitPrOpenedEvent || event instanceof GitPrMergedEvent) received.add(event);
        }
    }

    @BeforeEach void fixtures() {
        Object quota = org.springframework.test.util.ReflectionTestUtils.getField(context.getBean("gitHubWebhookService"), "quota");
        ((Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(quota, "buckets")).clear();
        Object peerQuota = org.springframework.test.util.ReflectionTestUtils.getField(context.getBean("gitHubWebhookController"), "quota");
        ((Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(peerQuota, "peers")).clear();
        Object global = org.springframework.test.util.ReflectionTestUtils.getField(peerQuota, "global");
        org.springframework.test.util.ReflectionTestUtils.setField(global, "tokens", 60.0);
        org.springframework.test.util.ReflectionTestUtils.setField(global, "lastSeen", System.nanoTime());
        jdbc.update("DELETE FROM repositories");
        jdbc.update("DELETE FROM boards");
        jdbc.update("DELETE FROM board_task_key_counters");
        jdbc.update("DELETE FROM workspaces WHERE slug LIKE 't049-%'");
        jdbc.update("DELETE FROM users WHERE email LIKE 't049-%'");
        probe.received.clear();
        author = user(); merger = user(); outsider = user();
        workspace = jdbc.queryForObject("INSERT INTO workspaces(name,slug,owner_id) VALUES ('t049',?,?) RETURNING id", UUID.class,
                "t049-" + UUID.randomUUID(), author);
        for (UUID member : List.of(author, merger))
            jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'MEMBER')", workspace, member);
        link(author, AUTHOR_GH); link(merger, MERGER_GH); link(outsider, OUTSIDER_GH);
        UUID board = jdbc.queryForObject("INSERT INTO boards(workspace_id,name) VALUES (?,'fixture') RETURNING id", UUID.class, workspace);
        UUID column = jdbc.queryForObject("INSERT INTO columns(board_id,name,position,status_category) VALUES (?,'fixture',0,'TODO') RETURNING id", UUID.class, board);
        task = jdbc.queryForObject("INSERT INTO tasks(column_id,title,position) VALUES (?,'fixture',0) RETURNING id", UUID.class, column);
        jdbc.update("INSERT INTO repositories(id,workspace_id,provider,remote_repo_id,name,repository_url,webhook_secret_ref) "
                + "VALUES (?,?,'GITHUB','123','fixture','https://github.com/test/repo','test:t049')", REPO, workspace);
    }

    @Test void linkedMemberOpensAndMergesAndTheStoredIdNeverLeavesTheOutbox() throws Exception {
        assertThat(send(pr("opened", 0, false, sender(MERGER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        assertThat(storedIds()).containsExactly(MERGER_GH);
        outbox.dispatch();
        assertThat(send(pr("closed", 1, true, sender(MERGER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        outbox.dispatch();
        assertThat(probe.received).hasSize(2);
        assertThat(probe.received.get(0)).isInstanceOf(GitPrOpenedEvent.class);
        assertThat(probe.received.get(1)).isInstanceOf(GitPrMergedEvent.class);
        assertThat(actors()).containsExactly(merger, merger);
        for (DevFlowEvent event : probe.received) {
            var tree = mapper.valueToTree(event);
            var names = new HashSet<String>();
            tree.fieldNames().forEachRemaining(names::add);
            assertThat(PUBLIC_FIELDS).containsAll(names);
            assertThat(tree.toString()).doesNotContain(Long.toString(MERGER_GH)).doesNotContain(Long.toString(AUTHOR_GH));
        }
    }

    @Test void mergerDiffersFromAuthorUsesTheMerger() throws Exception {
        assertThat(send(pr("closed", 0, true, sender(MERGER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        outbox.dispatch();
        assertThat(actors()).containsExactly(merger).doesNotContain(author);
    }

    @Test void unlinkedSenderPublishesNullAndCountsUnlinked() throws Exception {
        double before = outcome("unlinked");
        assertThat(send(pr("closed", 0, true, sender(STRANGER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        outbox.dispatch();
        assertThat(probe.received).hasSize(1);
        assertThat(actors()).containsOnlyNulls();
        assertThat(outcome("unlinked")).isEqualTo(before + 1);
    }

    @Test void linkedUserOutsideTheWorkspacePublishesNull() throws Exception {
        double before = outcome("not_member");
        assertThat(send(pr("closed", 0, true, sender(OUTSIDER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        outbox.dispatch();
        assertThat(actors()).containsOnlyNulls();
        assertThat(probe.received).hasSize(1);
        assertThat(outcome("not_member")).isEqualTo(before + 1);
    }

    @Test void botSenderIsNotStoredEvenWhenItsIdIsLinkedToAMember() throws Exception {
        double before = outcome("bot");
        assertThat(send(pr("closed", 0, true, sender(MERGER_GH, "Bot"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        assertThat(storedIds()).containsOnlyNulls().hasSize(1);
        outbox.dispatch();
        assertThat(actors()).containsOnlyNulls();
        assertThat(probe.received).hasSize(1);
        assertThat(outcome("bot")).isEqualTo(before + 1);
    }

    @Test void missingAndMalformedSendersAreAcceptedWithoutAnActor() throws Exception {
        int number = 0;
        for (Object sender : new Object[] {null, "text", Map.of("type", "User"), Map.of("id", "abc", "type", "User"),
                Map.of("id", -3, "type", "User"), Map.of("id", 1.5, "type", "User")}) {
            number++;
            assertThat(send(pr("closed", number, true, sender, AUTHOR_GH, number)).statusCode()).as(String.valueOf(sender)).isEqualTo(204);
        }
        assertThat(storedIds()).hasSize(6).containsOnlyNulls();
        outbox.dispatch();
        assertThat(probe.received).hasSize(6);
        assertThat(actors()).containsOnlyNulls();
    }

    @Test void commitRowsAreNeverAttributedEvenWithALinkedSender() throws Exception {
        String sha = "a".repeat(40);
        var body = json.writeValueAsString(Map.of("repository", Map.of("id", 123), "ref", "refs/heads/main", "after", sha, "deleted", false,
                "sender", sender(MERGER_GH, "User"),
                "commits", List.of(Map.of("id", sha, "message", "T-001", "timestamp", "2026-11-01T12:00:00Z"))));
        assertThat(send(body).statusCode()).isEqualTo(204);
        assertThat(jdbc.queryForList("SELECT actor_github_id FROM git_domain_event_outbox WHERE event_type='git.commit_linked'", Long.class))
                .hasSize(1).containsOnlyNulls();
    }

    @Test void aLinkCreatedAfterIngestIsPickedUpAtPublishTime() throws Exception {
        assertThat(send(pr("closed", 0, true, sender(STRANGER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        UUID late = user();
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'MEMBER')", workspace, late);
        link(late, STRANGER_GH);
        outbox.dispatch();
        assertThat(actors()).containsExactly(late);
    }

    @Test void aFailingLookupPublishesOnceWithNullAndCountsTheError() throws Exception {
        double before = outcome("error");
        assertThat(send(pr("closed", 0, true, sender(MERGER_GH, "User"), AUTHOR_GH)).statusCode()).isEqualTo(204);
        jdbc.execute("ALTER TABLE user_identities RENAME TO user_identities_t049_off");
        try { outbox.dispatch(); }
        finally { jdbc.execute("ALTER TABLE user_identities_t049_off RENAME TO user_identities"); }
        assertThat(probe.received).hasSize(1);
        assertThat(actors()).containsOnlyNulls();
        assertThat(outcome("error")).isEqualTo(before + 1);
        var row = jdbc.queryForMap("SELECT status,attempts FROM git_domain_event_outbox");
        assertThat(row).containsEntry("status", "PUBLISHED").containsEntry("attempts", 1);
        outbox.dispatch();
        assertThat(probe.received).hasSize(1);
    }

    // --- helpers ---

    UUID user() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name) VALUES (?,?,'x','t049')", id, "t049-" + id + "@example.test");
        return id;
    }
    void link(UUID user, long githubId) {
        jdbc.update("INSERT INTO user_identities(user_id,provider,provider_user_id,linked_at) VALUES (?,'GITHUB',?,now())", user, Long.toString(githubId));
    }
    double outcome(String outcome) { return metrics.counter("devflow.gitci.actor_resolution", "outcome", outcome).count(); }
    List<UUID> actors() {
        return probe.received.stream().map(e -> e instanceof GitPrOpenedEvent o ? o.actorId() : ((GitPrMergedEvent) e).actorId()).toList();
    }
    List<Long> storedIds() {
        return jdbc.query("SELECT actor_github_id FROM git_domain_event_outbox WHERE event_type IN ('git.pr_opened','git.pr_merged') ORDER BY created_at,id",
                (rs, n) -> (Long) rs.getObject(1));
    }
    static Map<String, Object> sender(long id, String type) { return Map.of("id", id, "type", type, "login", "someone"); }
    String pr(String action, int second, boolean merged, Object sender, long authorGithubId) throws Exception {
        return pr(action, second, merged, sender, authorGithubId, 1);
    }
    String pr(String action, int second, boolean merged, Object sender, long authorGithubId, int number) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("repository", Map.of("id", 123)); body.put("action", action); body.put("number", number);
        if (sender != null) body.put("sender", sender);
        body.put("pull_request", Map.of("number", number, "title", "T-001", "user", Map.of("id", authorGithubId, "type", "User"),
                "head", Map.of("ref", "feature/T-001", "repo", Map.of("id", 987)), "base", Map.of("ref", "main", "repo", Map.of("id", 123)),
                "updated_at", String.format("2026-11-01T12:00:%02dZ", second), "state", action.equals("closed") ? "closed" : "open", "merged", merged));
        return json.writeValueAsString(body);
    }
    HttpResponse<String> send(String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String event = body.contains("\"pull_request\"") ? "pull_request" : "push";
        Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/gitci/webhook/github?repositoryId=" + REPO))
                .timeout(java.time.Duration.ofSeconds(10)).header("Content-Type", "application/json")
                .header("X-Hub-Signature-256", "sha256=" + HexFormat.of().formatHex(mac.doFinal(bytes)))
                .header("X-GitHub-Delivery", UUID.randomUUID().toString()).header("X-GitHub-Event", event)
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
