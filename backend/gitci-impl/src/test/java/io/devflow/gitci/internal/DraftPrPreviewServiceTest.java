package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.DraftPrSuggestion;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

class DraftPrPreviewServiceTest {
    private static final String BROWSER = "b".repeat(43);
    private static final String GRANT = "g".repeat(43);
    private static final String TOKEN = "scoped-provider-token";
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(600);
    private static final String DIFF = """
            diff --git a/src/a.txt b/src/a.txt
            index 1234..5678 100644
            --- a/src/a.txt
            +++ b/src/a.txt
            @@ -1 +1 @@
            -hello
            +world
            """;

    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID grant = UUID.randomUUID();
    private final UUID preview = UUID.randomUUID();

    private DraftPrAdmission admission;
    private DraftPrAdmission.Admitted admitted;
    private AiServiceApi ai;
    private DraftPrBaseClient baseClient;
    private DraftPrPreviewStore store;
    private DraftPrPreviewService service;
    private DraftPrAdmission.Scope scope;
    private DraftPrAdmission.Request request;

    @BeforeEach
    void setUp() {
        admission = mock(DraftPrAdmission.class);
        admitted = mock(DraftPrAdmission.Admitted.class);
        ai = mock(AiServiceApi.class);
        baseClient = mock(DraftPrBaseClient.class);
        store = mock(DraftPrPreviewStore.class);
        scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                "f".repeat(40), repository, 456L, 123L, "org/repo", 1L, 1L, grant, EXPIRES);
        request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);
        when(admission.admit(any(DraftPrAdmission.Request.class))).thenReturn(admitted);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(TOKEN);
        service = new DraftPrPreviewService(admission, ai, baseClient, store, new SimpleMeterRegistry());
    }

    @Test
    void deniedAdmissionDoesNotCallAiOrProvider() {
        when(admission.admit(any(DraftPrAdmission.Request.class)))
                .thenThrow(GitCiReadException.draftAccessDenied());

        assertThatThrownBy(() -> service.create(actor, task, pipeline, BROWSER, GRANT))
                .isInstanceOfSatisfying(GitCiReadException.class,
                        failure -> assertThat(failure.code()).isEqualTo("DRAFT_PR_ACCESS_DENIED"));
        verifyNoInteractions(ai, baseClient, store);
    }

    @Test
    void generatesCanonicalPreviewWithoutPassingRepositoryOrCredentialToAi() {
        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenReturn(fix(DIFF, "789", 2));
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", "a".repeat(40), "c".repeat(40),
                Map.of("src/a.txt", "hello\n".getBytes(StandardCharsets.UTF_8)));
        when(baseClient.fetch(eq(scope), eq(TOKEN), eq(List.of("src/a.txt")))).thenReturn(base);
        when(store.save(eq(request), eq(admitted), any(DraftPrPatch.Result.class), eq(base)))
                .thenReturn(new DraftPrPreviewStore.Stored(preview, EXPIRES));

        DraftPrPreviewResult result = service.create(actor, task, pipeline, BROWSER, GRANT);

        assertThat(result.id()).isEqualTo(preview);
        assertThat(result.diff()).isEqualTo(DIFF);
        assertThat(result.files()).containsExactly("src/a.txt");
        assertThat(result.branch()).isEqualTo("main");
        assertThat(result.baseSha()).isEqualTo("a".repeat(40));
        assertThat(result.expiresAt()).isEqualTo(EXPIRES);
        assertThat(result.digest()).matches("[0-9a-f]{64}");

        verify(ai).suggestDraftPr(actor, task, pipeline);

        InOrder order = inOrder(admission, ai, baseClient, store);
        order.verify(admission).admit(request);
        order.verify(ai).suggestDraftPr(eq(actor), eq(task), eq(pipeline));
        order.verify(admission).requireCurrent(request, admitted);
        order.verify(baseClient).fetch(scope, TOKEN, List.of("src/a.txt"));
        order.verify(store).save(eq(request), eq(admitted), any(DraftPrPatch.Result.class), eq(base));
    }

    @Test
    void mismatchedAiIdentityIsUnavailableBeforeProviderOrPersistence() {
        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenReturn(fix(DIFF, "999", 2));

        assertThatThrownBy(() -> service.create(actor, task, pipeline, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_AI_UNAVAILABLE");
                });
        verify(admission, never()).requireCurrent(any(DraftPrAdmission.Request.class),
                any(DraftPrAdmission.Admitted.class));
        verifyNoInteractions(baseClient, store);
    }

    @Test
    void missingDiffAndPatchMismatchAreUnusable() {
        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenReturn(fix(null, "789", 2));

        assertUnusable(() -> service.create(actor, task, pipeline, BROWSER, GRANT));
        verifyNoInteractions(baseClient, store);

        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenReturn(fix(DIFF, "789", 2));
        DraftPrBaseClient.Base base = new DraftPrBaseClient.Base(
                "main", "a".repeat(40), "c".repeat(40),
                Map.of("src/a.txt", "different\n".getBytes(StandardCharsets.UTF_8)));
        when(baseClient.fetch(eq(scope), eq(TOKEN), anyList())).thenReturn(base);

        assertUnusable(() -> service.create(actor, task, pipeline, BROWSER, GRANT));
        verify(store, never()).save(any(DraftPrAdmission.Request.class),
                any(DraftPrAdmission.Admitted.class), any(DraftPrPatch.Result.class),
                any(DraftPrBaseClient.Base.class));
    }

    @Test
    void opaqueAiFailureBecomesSafeUnavailableAndQuotaRetryIsPreserved() {
        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenThrow(new RuntimeException("provider secret text"));
        assertThatThrownBy(() -> service.create(actor, task, pipeline, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.getMessage()).doesNotContain("secret");
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_AI_UNAVAILABLE");
                });

        when(ai.suggestDraftPr(eq(actor), eq(task), eq(pipeline)))
                .thenThrow(GitCiReadException.rateLimited(37));
        assertThatThrownBy(() -> service.create(actor, task, pipeline, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(failure.retryAfterSeconds()).isEqualTo(37L);
                });
    }

    private DraftPrSuggestion fix(String diff, String providerRunId, int runAttempt) {
        return new DraftPrSuggestion(workspace, task, pipeline.toString(), providerRunId, runAttempt, diff);
    }

    private static void assertUnusable(org.assertj.core.api.ThrowableAssert.ThrowingCallable callable) {
        assertThatThrownBy(callable).isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
            assertThat(failure.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
            assertThat(failure.code()).isEqualTo("DRAFT_PATCH_UNUSABLE");
        });
    }
}
