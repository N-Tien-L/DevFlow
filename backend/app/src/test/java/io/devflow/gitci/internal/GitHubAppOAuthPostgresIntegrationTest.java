package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.testsupport.SharedPostgresDatabase;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.List;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.HexFormat;
import java.nio.charset.StandardCharsets;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.MediaType;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** PostgreSQL 17 end-to-end tests for GitHub App redirect replay and session binding. */
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
        "devflow.board.git.auto-transition-enabled=false",
        "devflow.gitci.github-app.enabled=true",
        "devflow.gitci.github-app.app-id=101",
        "devflow.gitci.github-app.webhook-secret=synthetic-app-webhook-credential-0123456789",
        "devflow.gitci.github-webhook.enabled=true",
        "devflow.gitci.github-webhook.managed-only=true",
        "devflow.gitci.repository-onboarding.public-base-url=https://devflow.example.org",
        "devflow.gitci.repository-secrets.key=YWJjZGVmMDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODk=",
        "devflow.gitci.github-app.origin=https://devflow.example.org",
        "devflow.gitci.github-app.slug=devflow-test",
        "devflow.gitci.github-app.client-id=Iv1.test",
        "devflow.gitci.github-app.client-secret=synthetic-secret-for-github-test",
        "devflow.gitci.github-app.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="
})
class GitHubAppOAuthPostgresIntegrationTest extends SharedPostgresDatabase {
    static final Database DB = newPostgresDatabase();

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        r.add("spring.flyway.enabled", () -> "true");
    }

    @MockitoBean GitHubAppOAuthClient oauthClient;
    @MockitoBean GitHubAppCatalog catalog;
    @MockitoBean GitHubAppLifecycleAccess lifecycleAccess;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenProvider tokens;

    private UUID createUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name,status) VALUES (?,?,'hash','User','ACTIVE')",
                id, id + "@devflow.test");
        return id;
    }

    private UUID createWorkspace(UUID ownerId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'ws',?,?)",
                id, id.toString(), ownerId);
        return id;
    }

    private void addMember(UUID ws, UUID user, String role) {
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,?)", ws, user, role);
    }

    private UUID owner;
    private UUID workspace;
    private UUID family;
    private String bearer;
    private String start;
    private static final String ROOT = "/api/v1/gitci/github-app/";
    private static final String RETURN = "/github-app/return";
    private static final String BROWSER = "__Host-df-app-browser";
    private static final String HANDOFF = "__Host-df-app-handoff";

    @BeforeEach
    void prepare() {
        owner = createUser();
        workspace = createWorkspace(owner);
        addMember(workspace, owner, "OWNER");
        family = UUID.randomUUID();
        bearer = session(owner, family);
        start = "/api/v1/gitci/workspaces/" + workspace + "/github-app/start";
    }

    private String session(UUID user, UUID id) {
        jdbc.update("""
                INSERT INTO refresh_tokens(id,family_id,user_id,expires_at)
                VALUES (?,?,?,now()+interval '1 day')
                """, id, id, user);
        return "Bearer " + tokens.generateAccessToken(user, user + "@devflow.test", 0, id);
    }

    private record Flow(String state, Cookie browser) {}

    private Flow begin() throws Exception {
        var response = mvc.perform(post(start).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse();
        String url = json.readTree(response.getContentAsString()).path("url").asText();
        assertThat(url).startsWith("https://github.com/apps/devflow-test/installations/new?state=");
        assertThat(response.getHeader("Set-Cookie")).contains("Secure", "HttpOnly", "SameSite=Lax", "Path=/")
                .doesNotContain("Domain");
        return new Flow(url.split("state=")[1], response.getCookie(BROWSER));
    }

    private String consume(Flow flow) throws Exception {
        return mvc.perform(get(ROOT + "setup").param("state", flow.state()).param("installation_id", "999")
                        .header("Authorization", "Bearer malformed").cookie(flow.browser()))
                .andExpect(status().isSeeOther()).andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andReturn().getResponse().getRedirectedUrl();
    }

    @Test
    void simultaneousReturnsConsumeExactlyOneStateAndNeverCreateAnAssociation() throws Exception {
        var flow = begin();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> consume(flow));
            var two = pool.submit(() -> consume(flow));
            assertThat(java.util.List.of(one.get(10, TimeUnit.SECONDS), two.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(RETURN, RETURN + "?error=INVALID");
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE workspace_id=?", Long.class, workspace))
                .isZero();
    }

    @Test
    void continuationRequiresOriginalActiveFamilyAndManagerRole() throws Exception {
        var flow = begin();
        Cookie handoff = mvc.perform(get(ROOT + "setup").param("state", flow.state()).cookie(flow.browser()))
                .andExpect(status().isSeeOther()).andReturn().getResponse().getCookie(HANDOFF);
        UUID admin = createUser();
        addMember(workspace, admin, "ADMIN");
        for (String other : java.util.List.of(session(owner, UUID.randomUUID()), session(admin, UUID.randomUUID()))) {
            mvc.perform(post(ROOT + "continue").cookie(flow.browser(), handoff).header("Authorization", other))
                    .andExpect(status().isForbidden());
        }
        jdbc.update("UPDATE refresh_tokens SET revoked_at=now() WHERE family_id=?", family);
        mvc.perform(post(ROOT + "continue").cookie(flow.browser(), handoff).header("Authorization", bearer))
                .andExpect(status().isForbidden());
        bearer = session(owner, UUID.randomUUID());
        var next = begin();
        var nextCookie = mvc.perform(get(ROOT + "setup").param("state", next.state()).cookie(next.browser()))
                .andReturn().getResponse().getCookie(HANDOFF);
        jdbc.update("UPDATE workspace_members SET role='MEMBER' WHERE workspace_id=? AND user_id=?", workspace, owner);
        mvc.perform(post(ROOT + "continue").cookie(next.browser(), nextCookie).header("Authorization", bearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void securityExceptionsCoverOnlyExactCallbackGets() throws Exception {
        mvc.perform(get(ROOT + "callback")).andExpect(status().isSeeOther())
                .andExpect(header().string("Location", RETURN + "?error=INVALID"));
        mvc.perform(post(ROOT + "callback")).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT + "callback/extra")).andExpect(status().isUnauthorized());
        mvc.perform(post(start)).andExpect(status().isUnauthorized());
        mvc.perform(post(ROOT + "continue")).andExpect(status().isUnauthorized());
        mvc.perform(post(start).header("Authorization", "Bearer " + tokens.generateAccessToken(owner, "user@example.org")))
                .andExpect(status().isForbidden());
        mvc.perform(post(start).header("Authorization", "Bearer dfp_invalid"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(start).header("Authorization", bearer).header("Origin", "https://other.example"))
                .andExpect(status().isForbidden());
    }
    private int sendWebhook(String repositoryId, String body, String signature, String delivery, String event)
            throws Exception {
        return mvc.perform(post("/api/v1/gitci/webhook/github")
                        .queryParam("repositoryId", repositoryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", signature)
                        .header("X-GitHub-Delivery", delivery)
                        .header("X-GitHub-Event", event)
                        .content(body))
                .andReturn().getResponse().getStatus();
    }

    private static String pingBody(String id, String fullName) {
        return "{\"zen\":\"Keep it simple\",\"hook_id\":42,\"repository\":{\"id\":" + id
                + ",\"full_name\":\"" + fullName + "\"}}";
    }

    private void appDelivery(String event, String delivery, String body) throws Exception {
        mvc.perform(post("/api/v1/gitci/webhook/github-app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(body, "synthetic-app-webhook-credential-0123456789"))
                        .header("X-GitHub-Delivery", delivery)
                        .header("X-GitHub-Event", event)
                        .content(body))
                .andExpect(status().isNoContent());
    }

    @Test
    void previouslyUnmatchedRemovalFencesAnInFlightBind() throws Exception {
        UUID board = createBoard(workspace);
        Cookie[] cookies = grant(workspace);
        var verifying = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(catalog.verify("ghu_test_only",77,812)).thenAnswer(call -> {
            verifying.countDown();
            assertThat(release.await(8, TimeUnit.SECONDS)).isTrue();
            return new GitHubAppCatalog.Repository(812, "org/lost");
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var bind = executor.submit(() -> save(workspace,cookies,board,812,null)
                    .andReturn().getResponse().getStatus());
            try {
                assertThat(verifying.await(8, TimeUnit.SECONDS)).isTrue();
                appDelivery("installation_repositories", "remove-unmatched", """
                        {"action":"removed","installation":{"id":77,"app_id":101},
                         "repositories_removed":[{"id":812}],"repositories_added":[]}
                        """);
            } finally {
                release.countDown();
            }
            assertThat(bind.get(10, TimeUnit.SECONDS)).isEqualTo(409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE remote_repo_id='812'",
                Long.class)).isZero();
    }

    @Test
    void verifiedUninstallBeforeRollbackNeedsNoFurtherDelivery() throws Exception {
        UUID id = seedApp(347, 78);
        appDelivery("installation", "verified-uninstall",
                """
                {"action":"deleted","installation":{"id":78,"app_id":101}}
                """);
        mvc.perform(post(start.replace("/start","/connections/"+id+"/manual")).header("Authorization", bearer))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM repositories WHERE id=? AND connection_mode='MANUAL'
                    AND manual_ping_required AND NOT removal_pending
                    AND removal_repository_id IS NULL AND removal_installation_id IS NULL
                """, Long.class, id)).isOne();
    }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private UUID createBoard(UUID ws) {
        return jdbc.queryForObject("INSERT INTO boards(workspace_id,name,is_archived) VALUES (?,'Board',false) "
                + "RETURNING id", UUID.class, ws);
    }

    private UUID seedApp(long remote) {
        return seedApp(remote, 77);
    }

    private UUID seedApp(long remote, long installation) {
        UUID repository = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,board_id,provider,remote_repo_id,name,repository_url,
                    connection_mode,app_access,installation_id,binding_revision,opt_in_revision,draft_enabled)
                VALUES (?,?,?,'GITHUB',?,?,?,'APP','ACTIVE',?,1,1,true)
                """,repository,workspace,createBoard(workspace),Long.toString(remote),"org/test"+remote,
                "https://github.com/org/test"+remote, installation);
        return repository;
    }

    @Test
    void rollbackFencesOnlyOneBindingAndRequiresPingBeforeManualTraffic() throws Exception {
        UUID id = seedApp(345);
        UUID other = seedApp(346);
        String rollback = start.replace("/start","/connections/"+id+"/manual");
        var response = mvc.perform(post(rollback).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"))
                .andReturn().getResponse();
        String secret = json.readTree(response.getContentAsString()).path("webhookSecret").asText();
        assertThat(secret).isNotBlank();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM repositories WHERE id=? AND connection_mode='MANUAL' AND removal_pending
                    AND installation_id IS NULL AND NOT draft_enabled AND removal_repository_id=345
                    AND removal_installation_id=77 AND binding_revision=2
                """, Long.class, id)).isOne();
        assertThat(jdbc.queryForObject("SELECT draft_enabled FROM repositories WHERE id=?",Boolean.class,other)).isTrue();
        String push = "{\"repository\":{\"id\":345},\"deleted\":false,\"commits\":[],\"ref\":\"refs/heads/main\",\"after\":\""
                + "a".repeat(40) + "\"}";
        assertThat(sendWebhook(id.toString(),push,sign(push,secret),"before","push")).isEqualTo(401);
        String ping = pingBody("345","org/test345");
        assertThat(sendWebhook(id.toString(),ping,sign(ping,secret),"verify","ping")).isEqualTo(200);
        assertThat(sendWebhook(id.toString(),push,sign(push,secret),"after","push")).isEqualTo(204);
        var health = mvc.perform(get(start.replace("/github-app/start","/repositories")).header("Authorization",bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(health).contains("\"removalPending\":true", "\"connectionMode\":\"APP\"",
                "\"connectionMode\":\"MANUAL\"").doesNotContain(secret, "synthetic-app-webhook");
        mvc.perform(post(rollback).header("Authorization",bearer)).andExpect(status().isConflict());
        verifyNoInteractions(catalog, oauthClient);
        appDelivery("installation_repositories", "unrelated-repository-removal", """
                {"action":"removed","installation":{"id":77,"app_id":101},
                 "repositories_removed":[{"id":999}],"repositories_added":[]}
                """);
        assertThat(jdbc.queryForObject("SELECT removal_pending FROM repositories WHERE id=?",
                Boolean.class,id)).isTrue();
        when(lifecycleAccess.verifyRepositoryAbsent(eq(77L), eq(345L), anyLong())).thenReturn(true);
        appDelivery("installation_repositories", "exact-repository-removal", """
                {"action":"removed","installation":{"id":77,"app_id":101},
                 "repositories_removed":[{"id":345}],"repositories_added":[]}
                """);
        assertThat(jdbc.queryForObject("SELECT removal_pending OR draft_enabled FROM repositories WHERE id=?",
                Boolean.class,id)).isFalse();
    }

    private Cookie[] grant(UUID ws) throws Exception {
        when(oauthClient.exchange(anyString(),anyString())).thenReturn("ghu_test_only");
        var entry = mvc.perform(post("/api/v1/gitci/workspaces/"+ws+"/github-app/start")
                        .header("Authorization",bearer).param("existing","true"))
                .andExpect(status().isOk()).andReturn().getResponse();
        var browser = entry.getCookie(BROWSER);
        String state = json.readTree(entry.getContentAsString()).get("url").asText().split("&state=")[1];
        var callback = mvc.perform(get(ROOT+"callback").cookie(browser).param("state",state).param("code","abc"))
                .andExpect(status().isSeeOther()).andReturn().getResponse();
        var result = mvc.perform(post(ROOT+"continue").cookie(browser,callback.getCookie(HANDOFF))
                        .header("Authorization",bearer)).andExpect(status().isOk()).andReturn().getResponse();
        return new Cookie[]{browser,result.getCookie("__Host-df-app-grant")};
    }

    private org.springframework.test.web.servlet.ResultActions save(UUID ws, Cookie[] cookies, UUID board,
                                                                   long remote, UUID upgrade) throws Exception {
        return mvc.perform(post("/api/v1/gitci/workspaces/"+ws+"/github-app/connections")
                .cookie(cookies).header("Authorization",bearer).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(new GitHubAppConnections.Selection(77,remote,board,upgrade))));
    }

    @Test
    void liveSelectionRequiresCurrentPermissionAndBoardAndReusesExactlyOneBinding() throws Exception {
        UUID other = createWorkspace(owner);
        UUID board = createBoard(workspace);
        Cookie[] cookies = grant(workspace);
        String root = start.replace("/start","");
        var repo = new GitHubAppCatalog.Repository(801, "org/verified");
        when(catalog.installations("ghu_test_only")).thenReturn(List.of(new GitHubAppCatalog.Installation(77,"org")));
        when(catalog.repositories("ghu_test_only",77)).thenReturn(List.of(repo));
        mvc.perform(get(root+"/installations").cookie(cookies).header("Authorization",bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(77));
        mvc.perform(get(root+"/repositories").cookie(cookies).header("Authorization",bearer)
                        .param("installationId","77"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("org/verified"));
        save(workspace,cookies,createBoard(other),801,null).andExpect(status().isForbidden());
        when(catalog.verify("ghu_test_only",77,801)).thenThrow(GitHubAppOAuthService.Failure.denied())
                .thenAnswer(invocation -> {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    return repo;
                });
        save(workspace,cookies,board,801,null).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE workspace_id=?",Long.class,workspace))
                .isZero();
        String result = save(workspace,cookies,board,801,null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(result).doesNotContain("ghu_test_only");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_flows WHERE workspace_id=?",Long.class,workspace))
                .isZero();
        save(workspace,grant(workspace),board,801,null).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(json.readTree(result).path("id").asText()));
        assertThat(jdbc.queryForObject("SELECT binding_revision FROM repositories WHERE workspace_id=?",
                Long.class,workspace)).isOne();
    }

    @Test
    void upgradePreservesReceiptAndStopsManualIngress() throws Exception {
        UUID board = createBoard(workspace);
        var created = mvc.perform(post(start.replace("/github-app/start","/repositories"))
                        .header("Authorization",bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(java.util.Map.of("boardId",board,"repository","org/upgrade"))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        var data = json.readTree(created.getContentAsString());
        String id = data.path("repository").path("id").asText();
        String secret = data.path("webhookSecret").asText();
        String ping = pingBody("888","org/upgrade");
        assertThat(sendWebhook(id,ping,sign(ping,secret),"manual","ping")).isEqualTo(200);
        jdbc.update("""
                INSERT INTO github_webhook_delivery_attempts(repository_id,delivery_id,event_name,outcome)
                VALUES (?,'manual-failed','push','FAILED')
                """, UUID.fromString(id));
        Cookie[] cookies = grant(workspace);
        when(catalog.verify("ghu_test_only",77,888)).thenReturn(new GitHubAppCatalog.Repository(888,"org/renamed"));
        save(workspace,cookies,board,888,null).andExpect(status().isConflict());
        save(workspace,cookies,board,888,UUID.fromString(id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
        String health = start.replace("/github-app/start","/repositories");
        mvc.perform(get(health).header("Authorization",bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories[0].appAccess").value("ACTIVE"))
                .andExpect(jsonPath("$.repositories[0].verified").value(false))
                .andExpect(jsonPath("$.repositories[0].recentFailureCount").value(0))
                .andExpect(jsonPath("$.repositories[0].lastDeliveryAt").doesNotExist());
        appDelivery("push", "app-after-cutover", """
                {"installation":{"id":77,"app_id":101},"repository":{"id":888},"deleted":false,
                 "commits":[],"ref":"refs/heads/main","after":"%s"}
                """.formatted("a".repeat(40)));
        mvc.perform(get(health).header("Authorization",bearer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories[0].verified").value(true))
                .andExpect(jsonPath("$.repositories[0].lastDeliveryAt").isNotEmpty());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM github_webhook_delivery_attempts
                WHERE repository_id=? AND delivery_id IN ('manual','manual-failed','app-after-cutover')
                """, Long.class, UUID.fromString(id))).isEqualTo(3);
        assertThat(sendWebhook(id,ping,sign(ping,secret),"old","ping")).isEqualTo(401);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM repositories r JOIN github_webhook_receipts d ON r.id=d.repository_id
                WHERE r.id=? AND r.connection_mode='APP' AND d.delivery_id='manual'
                    AND r.webhook_secret_ciphertext IS NULL AND NOT r.draft_enabled
                """,Long.class,UUID.fromString(id))).isOne();
    }

    @Test
    void reorderedRemovalPreservesWarningUntilCurrentAbsenceIsConfirmed() throws Exception {
        UUID id = seedApp(351);
        mvc.perform(post(start.replace("/start","/connections/"+id+"/manual")).header("Authorization", bearer))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT removal_pending FROM repositories WHERE id=?",
                Boolean.class, id)).isTrue();
        when(lifecycleAccess.verifyRepositoryAbsent(eq(77L), eq(351L), anyLong())).thenReturn(false);
        appDelivery("installation_repositories", "stale-removal-351", """
                {"action":"removed","installation":{"id":77,"app_id":101},
                 "repositories_removed":[{"id":351}],"repositories_added":[],
                 "repository_selection":"selected"}
                """);
        assertThat(jdbc.queryForObject("SELECT removal_pending FROM repositories WHERE id=?",
                Boolean.class, id)).isTrue();
        when(lifecycleAccess.verifyRepositoryAbsent(eq(77L), eq(351L), anyLong())).thenReturn(true);
        appDelivery("installation_repositories", "confirmed-removal-351", """
                {"action":"removed","installation":{"id":77,"app_id":101},
                 "repositories_removed":[{"id":351,"full_name":"org/repo351"}],"repositories_added":[],
                 "repository_selection":"selected"}
                """);
        assertThat(jdbc.queryForObject("SELECT removal_pending FROM repositories WHERE id=?",
                Boolean.class, id)).isFalse();
    }

    @Test
    void verifiedResaveRefreshesRenamedActiveRepositoryAndInvalidatesOldScope() throws Exception {
        UUID board = createBoard(workspace);
        Cookie[] cookies = grant(workspace);
        when(catalog.verify("ghu_test_only",77,804))
                .thenReturn(new GitHubAppCatalog.Repository(804,"org/before"))
                .thenReturn(new GitHubAppCatalog.Repository(804,"org/after"));
        save(workspace,cookies,board,804,null).andExpect(status().isOk());
        UUID id = jdbc.queryForObject("SELECT id FROM repositories WHERE workspace_id=? AND remote_repo_id='804'",
                UUID.class, workspace);
        jdbc.update("""
                INSERT INTO github_app_flows(id,workspace_id,actor_id,task_id,repository_id,intent,
                    state_hash,browser_hash,created_at,expires_at)
                VALUES (?,?,?,?,?,'DRAFT',?,?,now(),now()+interval '5 minutes')
                """, UUID.randomUUID(), workspace, owner, UUID.randomUUID(), id,
                "c".repeat(64), "d".repeat(64));
        save(workspace,grant(workspace),board,804,null).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id.toString()));
        assertThat(jdbc.queryForObject("SELECT name FROM repositories WHERE id=?", String.class, id))
                .isEqualTo("org/after");
        assertThat(jdbc.queryForObject("SELECT binding_revision FROM repositories WHERE id=?", Long.class, id))
                .isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_flows WHERE repository_id=?",
                Long.class, id)).isZero();
        mvc.perform(get(start.replace("/github-app/start","/repositories")).header("Authorization",bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repositories[0].repository").value("org/after"));
    }

    @Test
    void concurrentCrossWorkspaceClaimsProduceOneWinner() throws Exception {
        UUID second = createWorkspace(owner);
        addMember(second,owner,"ADMIN");
        UUID firstBoard = createBoard(workspace);
        UUID secondBoard = createBoard(second);
        var first = grant(workspace);
        var other = grant(second);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        when(catalog.verify("ghu_test_only",77,900)).thenAnswer(call -> {
            barrier.await(5,TimeUnit.SECONDS);
            return new GitHubAppCatalog.Repository(900,"org/conflict");
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> save(workspace,first,firstBoard,900,null).andReturn().getResponse().getStatus());
            var b = pool.submit(() -> save(second,other,secondBoard,900,null).andReturn().getResponse().getStatus());
            assertThat(List.of(a.get(12,TimeUnit.SECONDS),b.get(12,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM repositories WHERE remote_repo_id='900'",Long.class)).isOne();
    }
    @Test
    void pendingManualRequiresExplicitMatchingLocalIdAndCanonicalName() throws Exception {
        UUID board = createBoard(workspace);
        var created = mvc.perform(post(start.replace("/github-app/start","/repositories"))
                        .header("Authorization",bearer).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(java.util.Map.of("boardId",board,"repository","Org/Pending"))))
                .andExpect(status().isCreated()).andReturn().getResponse();
        UUID id = UUID.fromString(json.readTree(created.getContentAsString()).at("/repository/id").asText());
        Cookie[] cookies = grant(workspace);
        when(catalog.verify("ghu_test_only",77,802)).thenReturn(new GitHubAppCatalog.Repository(802,"org/different"),
                new GitHubAppCatalog.Repository(802,"org/pending"));
        save(workspace,cookies,board,802,id).andExpect(status().isConflict());
        save(workspace,cookies,board,802,null).andExpect(status().isConflict());
        save(workspace,cookies,board,802,id).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id.toString()));
        assertThat(jdbc.queryForObject("SELECT remote_repo_id FROM repositories WHERE id=?",String.class,id))
                .isEqualTo("802");
    }

    @Test
    void cancellingSelectionPurgesOnlyTheOriginalGrant() throws Exception {
        Cookie[] first = grant(workspace);
        Cookie[] second = grant(workspace);
        String cancel = start.replace("/start","/cancel");
        mvc.perform(post(cancel).header("Authorization",bearer).cookie(second[0],first[1]))
                .andExpect(status().isBadRequest());
        mvc.perform(post(cancel).header("Authorization",bearer).cookie(first))
                .andExpect(status().isNoContent()).andExpect(header().string("Cache-Control","no-store"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM github_app_flows WHERE workspace_id=?",
                Long.class,workspace)).isOne();
        mvc.perform(get(start.replace("/start","/installations")).cookie(first).header("Authorization",bearer))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(catalog);
    }
}
