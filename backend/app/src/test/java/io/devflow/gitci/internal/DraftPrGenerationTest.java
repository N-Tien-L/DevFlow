package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.AiService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.fix.SuggestedFixService;
import io.devflow.ai.internal.llm.AiChatClientConfig;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DraftPrGenerationTest {
    private static final String REPO = "org/repo";
    private static final String BASE = "a".repeat(40);
    private static final String TREE = "b".repeat(40);
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private static final Instant EXPIRES = NOW.plusSeconds(600);
    private static final String TOKEN = "synthetic-token";
    private static final String BROWSER = "synthetic-browser";
    private static final String GRANT = "synthetic-grant";

    private final UUID actor = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID board = UUID.randomUUID();
    private final UUID task = UUID.randomUUID();
    private final UUID pipeline = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();

    @ParameterizedTest
    @CsvSource({"10, 100000, true", "10, 100001, false", "11, 100000, false"})
    void enforcesExactByteAndFileLimitsFromModelResponseToPreview(int fileCount, int bytes, boolean accepted)
            throws Exception {
        Map<String, byte[]> files = new LinkedHashMap<>();
        StringBuilder patch = new StringBuilder();
        for (int i = 0; i < fileCount; i++) {
            String path = "src/file" + i + ".txt";
            files.put(path, "old\n".getBytes(StandardCharsets.UTF_8));
            patch.append("--- a/").append(path).append("\n+++ b/").append(path)
                    .append("\n@@ -1 +1 @@\n-old\n+new");
            if (i == fileCount - 1) {
                int remaining = bytes - patch.length() - 2;
                patch.append("é".repeat(remaining / 2)).append("x".repeat(remaining % 2)).append(' ');
            }
            patch.append('\n');
        }
        String diff = patch.toString();
        assertThat(diff.getBytes(StandardCharsets.UTF_8)).hasSize(bytes);
        String response = new ObjectMapper().writeValueAsString(
                Map.of("summary", "Likely cause", "steps", List.of("Change the files"), "diff", diff,
                        "confidence", "LOW", "caveats", List.of()));
        ChatModel model = prompt -> {
            assertThat(prompt.getOptions().getMaxTokens()).isEqualTo(32_768);
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response))));
        };

        new ApplicationContextRunner()
                .withUserConfiguration(AiChatClientConfig.class, AiChatGateway.class, AiMetrics.class)
                .withBean(AiProperties.class, AiProperties::new)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(ChatModel.class, () -> model, definition -> definition.setPrimary(true))
                .run(context -> {
                    AiService ai = aiService(new SuggestedFixService(
                            context.getBean(AiChatGateway.class), mock(AiRateLimiter.class),
                            membership, boardApi, resolver(), context.getBean(AiProperties.class),
                            context.getBeanProvider(MeterRegistry.class)));
                    assertPreview(ai, files, diff, accepted);
                });
    }

    @org.junit.jupiter.api.Test
    void actualAiRateLimiterExhaustionBecomesRetryable429WithoutModelCall() {
        AiProperties properties = new AiProperties();
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<MeterRegistry> registryProvider =
                mock(org.springframework.beans.factory.ObjectProvider.class);
        when(registryProvider.getIfAvailable(any())).thenReturn(metrics);
        AiRateLimiter limiter = new AiRateLimiter(properties, registryProvider);
        boolean exhausted = false;
        for (int i = 0; i < 100_000; i++) {
            try {
                limiter.check(actor, "test");
            } catch (RuntimeException denied) {
                exhausted = true;
                break;
            }
        }
        assertThat(exhausted).isTrue();

        AiChatGateway gateway = mock(AiChatGateway.class);
        SuggestedFixService fixes = new SuggestedFixService(
                gateway, limiter, membership, boardApi, resolver(), properties, registryProvider);
        AiService ai = aiService(fixes);

        DraftPrAdmission admission = mock(DraftPrAdmission.class);
        DraftPrAdmission.Admitted admitted = mock(DraftPrAdmission.Admitted.class);
        DraftPrAdmission.Scope scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                BASE, repository, 456L, 123L, REPO, 1L, 1L, UUID.randomUUID(), EXPIRES);
        DraftPrAdmission.Request request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);
        when(admission.admit(request)).thenReturn(admitted);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(TOKEN);
        DraftPrBaseClient provider = mock(DraftPrBaseClient.class);
        DraftPrPreviewStore store = mock(DraftPrPreviewStore.class);
        DraftPrPreviewService previews = new DraftPrPreviewService(
                admission, ai, provider, store, metrics);

        assertThatThrownBy(() -> previews.create(actor, task, pipeline, BROWSER, GRANT))
                .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                    assertThat(failure.status().value()).isEqualTo(429);
                    assertThat(failure.code()).isEqualTo("DRAFT_PR_AI_RATE_LIMITED");
                    assertThat(failure.retryAfterSeconds()).isBetween(1L, 3600L);
                });
        verifyNoInteractions(gateway, provider, store);
    }

    private final WorkspaceMembershipChecker membership = mock(WorkspaceMembershipChecker.class);
    private final BoardApi boardApi = mock(BoardApi.class);

    private TaskCiSummaryResolver resolver() {
        GitCiApi gitCiApi = mock(GitCiApi.class);
        CiSummaryRepository summaries = mock(CiSummaryRepository.class);
        when(boardApi.findTaskContext(task)).thenReturn(Optional.of(new TaskContext(workspace, board, actor, false)));
        when(gitCiApi.findLinkedFailedAttemptForTask(workspace, task, pipeline.toString())).thenReturn(Optional.of(
                new TaskFailedCiAttempt(pipeline, "789", 2, UUID.randomUUID(), "READY", null, BASE, REPO, NOW)));
        when(summaries.findByWorkspaceIdAndPipelineId(workspace, pipeline.toString())).thenReturn(Optional.of(
                new CiSummaryEntity(pipeline.toString(), workspace, "789", 2, REPO, BASE,
                        "Test failure summary", CiSummarySource.LLM)));
        return new TaskCiSummaryResolver(gitCiApi, summaries, membership);
    }

    private static AiService aiService(SuggestedFixService fixes) {
        return new AiService(null, null, null, null, null, null, fixes, null, null, null);
    }

    private void assertPreview(AiService ai, Map<String, byte[]> files, String diff, boolean accepted) {
        DraftPrAdmission admission = mock(DraftPrAdmission.class);
        DraftPrAdmission.Admitted admitted = mock(DraftPrAdmission.Admitted.class);
        DraftPrAdmission.Scope scope = new DraftPrAdmission.Scope(actor, workspace, board, task, pipeline, "789", 2,
                BASE, repository, 456L, 123L, REPO, 1L, 1L, UUID.randomUUID(), EXPIRES);
        DraftPrAdmission.Request request = new DraftPrAdmission.Request(actor, task, pipeline, BROWSER, GRANT);
        when(admission.admit(request)).thenReturn(admitted);
        when(admitted.scope()).thenReturn(scope);
        when(admitted.credential()).thenReturn(TOKEN);

        DraftPrBaseClient provider = mock(DraftPrBaseClient.class);
        DraftPrPreviewStore store = mock(DraftPrPreviewStore.class);
        DraftPrPreviewService previews = new DraftPrPreviewService(
                admission, ai, provider, store, new SimpleMeterRegistry());
        if (accepted) {
            List<String> paths = List.copyOf(files.keySet());
            DraftPrBaseClient.Base base = new DraftPrBaseClient.Base("main", BASE, TREE, files);
            when(provider.fetch(scope, TOKEN, paths)).thenReturn(base);
            when(store.save(eq(request), eq(admitted), any(DraftPrPatch.Result.class), eq(base)))
                    .thenReturn(new DraftPrPreviewStore.Stored(UUID.randomUUID(), EXPIRES));

            DraftPrPreviewResult preview = previews.create(actor, task, pipeline, BROWSER, GRANT);
            assertThat(preview.diff()).isEqualTo(diff);
            assertThat(preview.files()).containsExactlyElementsOf(paths);
        } else {
            assertThatThrownBy(() -> previews.create(actor, task, pipeline, BROWSER, GRANT))
                    .isInstanceOfSatisfying(DraftPrPreviewException.class, failure -> {
                        assertThat(failure.status().value()).isEqualTo(422);
                        assertThat(failure.code()).isEqualTo("DRAFT_PATCH_UNUSABLE");
                    });
            verifyNoInteractions(provider, store);
        }
    }
}
