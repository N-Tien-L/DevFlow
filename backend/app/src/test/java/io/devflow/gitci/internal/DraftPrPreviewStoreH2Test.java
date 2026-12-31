package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class DraftPrPreviewStoreH2Test {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final String BASE_SHA = "a".repeat(40);
    private static final String TREE_SHA = "c".repeat(40);
    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -café
            +naïve
            """;

    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID flow = UUID.randomUUID();

    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private GitHubAppOAuthConfig oauth;
    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Request request;
    private DraftPrPreviewStore store;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource data = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(data);
        transactions = new DataSourceTransactionManager(data);
        jdbc.execute("""
                CREATE TABLE github_app_flows(id UUID PRIMARY KEY, actor_id UUID NOT NULL,
                    expires_at TIMESTAMP WITH TIME ZONE NOT NULL, repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    UNIQUE(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("""
                CREATE TABLE github_draft_previews(id UUID PRIMARY KEY, flow_id UUID NOT NULL,
                    repository_id UUID NOT NULL, task_id UUID NOT NULL,
                    grant_expires_at TIMESTAMP WITH TIME ZONE NOT NULL, pipeline_id UUID NOT NULL,
                    run_attempt INTEGER NOT NULL, binding_revision BIGINT NOT NULL,
                    opt_in_revision BIGINT NOT NULL, base_ref VARCHAR(1024) NOT NULL,
                    base_sha VARCHAR(40) NOT NULL, base_tree_sha VARCHAR(40) NOT NULL,
                    digest VARCHAR(64) NOT NULL, file_count SMALLINT NOT NULL,
                    diff_bytes INTEGER NOT NULL, patch_envelope BYTEA,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL, expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    FOREIGN KEY(flow_id,grant_expires_at,repository_id,task_id)
                        REFERENCES github_app_flows(id,expires_at,repository_id,task_id))
                """);
        jdbc.execute("CREATE TABLE github_draft_operations(preview_id UUID PRIMARY KEY)");
        Instant grantExpires = NOW.plusSeconds(600);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, "org/repo", 1L, 1L, flow, grantExpires);
        request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);
        jdbc.update("INSERT INTO github_app_flows VALUES (?,?,?,?,?)",
                flow, actor, Timestamp.from(grantExpires), repository, task);
        oauth = new GitHubAppOAuthConfig(true, "https://devflow.example.org", "devflow-test", "Iv1.test",
                "synthetic-client-secret", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn("scoped-provider-token");
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            return null;
        }).when(admission).requireCurrent(any(DraftPrAdmission.Request.class), eq(admitted));
        store = new DraftPrPreviewStore(jdbc, transactions, admission, oauth,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void persistsImmutableEncryptedPreviewAndDecryptsExactBytes() {
        byte[] before = "café\n".getBytes(StandardCharsets.UTF_8);
        DraftPrPatch.Result patch = DraftPrPatch.parse(DIFF)
                .apply(Map.of("src/a.txt", before));
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", BASE_SHA, TREE_SHA, Map.of("src/a.txt", before));

        DraftPrPreviewStore.Stored stored = store.save(request, admitted, patch, base);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM github_draft_previews WHERE id=?", stored.id());
        assertThat(stored.expiresAt()).isEqualTo(NOW.plusSeconds(600));
        assertThat(((OffsetDateTime) row.get("expires_at")).toInstant()).isEqualTo(stored.expiresAt());
        assertThat(row.get("digest")).isEqualTo(patch.digest());
        assertThat(((Number) row.get("file_count")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("diff_bytes")).intValue())
                .isEqualTo(patch.diff().getBytes(StandardCharsets.UTF_8).length);

        String context = DraftPrPreviewStore.context(scope, stored.id(), base.branch(),
                base.baseSha(), base.baseTreeSha(), stored.expiresAt(), patch.digest());
        String decrypted = oauth.open(context, (byte[]) row.get("patch_envelope"));
        DraftPrPreviewPayload.Decoded payload = DraftPrPreviewPayload.decode(decrypted);

        assertThat(payload.diff()).isEqualTo(patch.diff());
        assertThat(payload.files()).containsOnlyKeys("src/a.txt");
        assertThat(payload.files().get("src/a.txt")).isEqualTo(patch.files().get("src/a.txt"));
        assertThat(payload.files().get("src/a.txt"))
                .isEqualTo("naïve\n".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void truncatesGeneratedTimestampsToPersistedMicrosForAad() {
        Instant created = Instant.parse("2026-12-20T00:00:00.123456789Z");
        Instant grantExpires = Instant.parse("2026-12-20T00:30:00Z");
        UUID nanoFlow = UUID.randomUUID();
        DraftPrAdmission.Scope nanoScope = new DraftPrAdmission.Scope(actor, workspace, board, task,
                pipeline, "789", 2, "f".repeat(40), repository, 456L, 123L, "org/repo",
                1L, 1L, nanoFlow, grantExpires);
        jdbc.update("INSERT INTO github_app_flows VALUES (?,?,?,?,?)",
                nanoFlow, actor, Timestamp.from(grantExpires), repository, task);
        when(admitted.scope()).thenReturn(nanoScope);
        DraftPrPreviewStore nanoStore = new DraftPrPreviewStore(jdbc, transactions, admission, oauth,
                Clock.fixed(created, ZoneOffset.UTC));

        byte[] before = "café\n".getBytes(StandardCharsets.UTF_8);
        DraftPrPatch.Result patch = DraftPrPatch.parse(DIFF).apply(Map.of("src/a.txt", before));
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", BASE_SHA, TREE_SHA, Map.of("src/a.txt", before));
        DraftPrPreviewStore.Stored stored = nanoStore.save(request, admitted, patch, base);

        Instant expectedCreated = created.truncatedTo(ChronoUnit.MICROS);
        Instant expectedExpires = expectedCreated.plusSeconds(900);
        assertThat(stored.expiresAt()).isEqualTo(expectedExpires);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM github_draft_previews WHERE id=?", stored.id());
        assertThat(((OffsetDateTime) row.get("created_at")).toInstant()).isEqualTo(expectedCreated);
        assertThat(((OffsetDateTime) row.get("expires_at")).toInstant()).isEqualTo(expectedExpires);

        String context = DraftPrPreviewStore.context(nanoScope, stored.id(), base.branch(),
                base.baseSha(), base.baseTreeSha(), expectedExpires, patch.digest());
        DraftPrPreviewPayload.Decoded payload = DraftPrPreviewPayload.decode(
                oauth.open(context, (byte[]) row.get("patch_envelope")));
        assertThat(payload.diff()).isEqualTo(patch.diff());
    }

    @Test
    void cancellationIsOwnerOnlyAndConflictsWithAnAdmittedOperation() {
        DraftPrPreviewStore.Stored stored = persistSample();
        UUID otherActor = UUID.randomUUID();

        assertNotFound(() -> store.cancel(otherActor, task, stored.id()));
        assertNotFound(() -> store.cancel(actor, UUID.randomUUID(), stored.id()));

        jdbc.update("INSERT INTO github_draft_operations VALUES (?)", stored.id());
        assertThatThrownBy(() -> store.cancel(actor, task, stored.id()))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_CONFLICT");
                });

        jdbc.update("DELETE FROM github_draft_operations WHERE preview_id=?", stored.id());
        store.cancel(actor, task, stored.id());
        assertThat(jdbc.queryForObject(
                "SELECT patch_envelope FROM github_draft_previews WHERE id=?", byte[].class, stored.id())).isNull();
    }

    private DraftPrPreviewStore.Stored persistSample() {
        byte[] before = "café\n".getBytes(StandardCharsets.UTF_8);
        DraftPrPatch.Result patch = DraftPrPatch.parse(DIFF).apply(Map.of("src/a.txt", before));
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", BASE_SHA, TREE_SHA, Map.of("src/a.txt", before));
        return store.save(request, admitted, patch, base);
    }

    private static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
        assertThatThrownBy(callable).isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
            assertThat(failure.status().value()).isEqualTo(404);
            assertThat(failure.code()).isEqualTo("DRAFT_PR_PREVIEW_NOT_FOUND");
        });
    }
}
