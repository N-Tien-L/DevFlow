package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.testsupport.SharedPostgresDatabase;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "devflow.gitci.outbox.worker-enabled=false",
        "devflow.gitci.ci.fetch-enabled=false",
        "devflow.gitci.ci.publish-enabled=false",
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
        "devflow.gitci.github-app.key=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
        "devflow.gitci.draft-pr.enabled=true"
})
class DraftPrSettingsPostgresIntegrationTest extends SharedPostgresDatabase {
    private static final Database DB = newPostgresDatabase();

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", DB::getJdbcUrl);
        properties.add("spring.datasource.username", DB::getUsername);
        properties.add("spring.datasource.password", DB::getPassword);
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        properties.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtTokenProvider tokens;
    @Autowired private PlatformTransactionManager transactions;

    private UUID actor;
    private UUID repository;
    private UUID workspace;
    private String authorization;
    private String settings;

    @BeforeEach
    void setUp() {
        actor = UUID.randomUUID();
        repository = UUID.randomUUID();
        workspace = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        String email = actor + "@devflow.test";
        jdbc.update("INSERT INTO users(id,email,password_hash,full_name,status) VALUES (?,?,'hash','User','ACTIVE')",
                actor, email);
        jdbc.update("INSERT INTO workspaces(id,name,slug,owner_id) VALUES (?,'ws',?,?)",
                workspace, workspace.toString(), actor);
        jdbc.update("INSERT INTO workspace_members(workspace_id,user_id,role) VALUES (?,?,'ADMIN')", workspace, actor);
        jdbc.update("INSERT INTO refresh_tokens(id,family_id,user_id,expires_at) VALUES (?,?,?,now()+interval '1 day')",
                session, session, actor);
        jdbc.update("""
                INSERT INTO repositories(id,workspace_id,board_id,provider,remote_repo_id,name,repository_url,
                    connection_mode,app_access,installation_id,binding_revision)
                VALUES (?,?,?,'GITHUB',?,'org/repo','https://github.com/org/repo','APP','ACTIVE',123,1)
                """, repository, workspace, UUID.randomUUID(), Long.toString(Math.abs(repository.getMostSignificantBits() / 2) + 1));
        authorization = "Bearer " + tokens.generateAccessToken(actor, email, 0, session);
        settings = "/api/v1/gitci/workspaces/" + workspace + "/repositories/" + repository + "/draft-pr-settings";
    }

    @Test
    void activeAppDefaultsOffAndOnlyTransitionsAdvanceTheRevision() throws Exception {
        mvc.perform(get(settings).header("Authorization", authorization))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.optInRevision").value(0));
        update(true, 1);
        update(true, 1);
        update(false, 2);
        update(true, 3);
    }

    @Test
    void authenticationRoleAndBrowserOriginProtectTheMutation() throws Exception {
        mvc.perform(patch(settings).contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(patch(settings).header("Authorization", authorization).header("Sec-Fetch-Site", "cross-site")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE workspace_members SET role='MEMBER' WHERE workspace_id=? AND user_id=?", workspace, actor);
        mvc.perform(patch(settings).header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("DRAFT_PR_ACCESS_DENIED"));
        assertThat(jdbc.queryForObject("SELECT opt_in_revision FROM repositories WHERE id=?", Long.class, repository))
                .isZero();
    }

    @Test
    void concurrentDemotionSerializesBeforeManagerSettingWrite() throws Exception {
        CountDownLatch demotionLocked = new CountDownLatch(1);
        CountDownLatch releaseDemotion = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Void> demotion = executor.submit(() -> {
                new TransactionTemplate(transactions).executeWithoutResult(status -> {
                    jdbc.update("UPDATE workspace_members SET role='MEMBER' WHERE workspace_id=? AND user_id=?",
                            workspace, actor);
                    demotionLocked.countDown();
                    await(releaseDemotion);
                });
                return null;
            });
            assertThat(demotionLocked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Integer> update = executor.submit(() -> mvc.perform(patch(settings)
                            .header("Authorization", authorization)
                            .header("Origin", "https://devflow.example.org")
                            .header("Sec-Fetch-Site", "same-origin")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                    .andReturn().getResponse().getStatus());
            awaitBlockedOrDone(update);
            releaseDemotion.countDown();
            demotion.get(10, TimeUnit.SECONDS);
            assertThat(update.get(10, TimeUnit.SECONDS)).isEqualTo(403);
        } finally {
            releaseDemotion.countDown();
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT opt_in_revision FROM repositories WHERE id=?", Long.class, repository))
                .isZero();
    }

    @Test
    void invisibleRepositoryAndManualConnectionCannotExposeOrChangeSettings() throws Exception {
        mvc.perform(get(settings.replace(repository.toString(), UUID.randomUUID().toString()))
                        .header("Authorization", authorization)).andExpect(status().isNotFound());
        jdbc.update("""
                UPDATE repositories SET connection_mode='MANUAL', app_access=null, installation_id=null,
                  webhook_secret_ref='legacy' WHERE id=?
                """, repository);
        mvc.perform(patch(settings).header("Authorization", authorization)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DRAFT_PR_DISABLED"));
    }

    @Test
    void enablementRequiresAnExplicitJsonBoolean() throws Exception {
        for (String payload : new String[]{"{}", "{\"enabled\":null}", "{\"enabled\":\"true\"}"}) {
            mvc.perform(patch(settings).header("Authorization", authorization)
                            .contentType(MediaType.APPLICATION_JSON).content(payload))
                    .andExpect(status().isBadRequest());
        }
    }

    private void awaitBlockedOrDone(Future<?> request) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!request.isDone() && System.nanoTime() < deadline) {
            Boolean waiting = jdbc.queryForObject("""
                    SELECT EXISTS (
                        SELECT 1 FROM pg_stat_activity
                        WHERE datname=current_database() AND wait_event_type='Lock'
                          AND query ILIKE '%workspace_members%')
                    """, Boolean.class);
            if (Boolean.TRUE.equals(waiting)) {
                return;
            }
            Thread.sleep(10);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private void update(boolean enabled, long revision) throws Exception {
        mvc.perform(patch(settings).header("Authorization", authorization)
                        .header("Origin", "https://devflow.example.org").header("Sec-Fetch-Site", "same-origin")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":" + enabled + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(enabled)).andExpect(jsonPath("$.optInRevision").value(revision));
        assertThat(jdbc.queryForObject("SELECT opt_in_revision FROM repositories WHERE id=?", Long.class, repository))
                .isEqualTo(revision);
    }
}
