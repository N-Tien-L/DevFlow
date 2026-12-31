package io.devflow.gitci.internal;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.DraftPrSuggestion;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class DraftPrPreviewService {
    private final DraftPrAdmission admission;
    private final AiServiceApi ai;
    private final DraftPrBaseClient baseClient;
    private final DraftPrPreviewStore store;
    private final MeterRegistry metrics;

    @Autowired
    DraftPrPreviewService(DraftPrAdmission admission, ObjectProvider<AiServiceApi> ai,
            DraftPrBaseClient baseClient, DraftPrPreviewStore store, MeterRegistry metrics) {
        this(admission, ai.getIfAvailable(), baseClient, store, metrics);
    }

    DraftPrPreviewService(DraftPrAdmission admission, AiServiceApi ai, DraftPrBaseClient baseClient,
            DraftPrPreviewStore store, MeterRegistry metrics) {
        this.admission = admission;
        this.ai = ai;
        this.baseClient = baseClient;
        this.store = store;
        this.metrics = metrics;
    }

    DraftPrPreviewResult create(UUID actorId, UUID taskId, UUID pipelineId,
            String browser, String grantHandle) {
        Timer.Sample sample = Timer.start(metrics);
        String outcome = "error";
        try {
            DraftPrAdmission.Request request =
                    new DraftPrAdmission.Request(actorId, taskId, pipelineId, browser, grantHandle);
            DraftPrAdmission.Admitted admitted = admission.admit(request);
            DraftPrAdmission.Scope scope = admitted.scope();

            DraftPrSuggestion fix;
            if (ai == null) {
                throw DraftPrPreviewException.aiUnavailable();
            }
            try {
                fix = ai.suggestDraftPr(actorId, taskId, pipelineId);
            } catch (RuntimeException failure) {
                throw mapAiFailure(failure);
            }
            if (!matches(scope, fix)) {
                throw DraftPrPreviewException.aiUnavailable();
            }

            admission.requireCurrent(request, admitted);
            if (fix.diff() == null) {
                throw DraftPrPreviewException.unusable();
            }
            DraftPrPatch patch;
            try {
                patch = DraftPrPatch.parse(fix.diff());
            } catch (IllegalArgumentException invalid) {
                throw DraftPrPreviewException.unusable();
            }

            DraftPrBaseClient.Base base = baseClient.fetch(scope, admitted.credential(), patch.paths());
            DraftPrPatch.Result applied;
            try {
                applied = patch.apply(base.files());
            } catch (IllegalArgumentException invalid) {
                throw DraftPrPreviewException.unusable();
            }

            DraftPrPreviewStore.Stored stored = store.save(request, admitted, applied, base);
            outcome = "ok";
            return new DraftPrPreviewResult(stored.id(), applied.digest(), applied.diff(),
                    List.copyOf(applied.files().keySet()), base.branch(), base.baseSha(), stored.expiresAt());
        } catch (DraftPrPreviewException failure) {
            outcome = switch (failure.status().value()) {
                case 422 -> "unusable";
                case 429 -> "limited";
                case 409 -> "conflict";
                default -> failure.status().is5xxServerError() ? "unavailable" : "denied";
            };
            throw failure;
        } catch (GitCiReadException failure) {
            outcome = failure.status() == HttpStatus.TOO_MANY_REQUESTS ? "limited" : "denied";
            throw failure;
        } finally {
            sample.stop(metrics.timer("gitci.draft_pr.preview", "outcome", outcome));
        }
    }

    void cancel(UUID actorId, UUID taskId, UUID previewId) {
        Timer.Sample sample = Timer.start(metrics);
        String outcome = "error";
        try {
            store.cancel(actorId, taskId, previewId);
            outcome = "ok";
        } catch (DraftPrPreviewException failure) {
            outcome = switch (failure.status().value()) {
                case 409 -> "conflict";
                case 404 -> "not_found";
                default -> "denied";
            };
            throw failure;
        } finally {
            sample.stop(metrics.timer("gitci.draft_pr.cancel", "outcome", outcome));
        }
    }

    private static boolean matches(DraftPrAdmission.Scope scope, DraftPrSuggestion fix) {
        return fix != null
                && Objects.equals(scope.workspaceId(), fix.workspaceId())
                && Objects.equals(scope.taskId(), fix.taskId())
                && scope.pipelineId().toString().equals(fix.pipelineId())
                && scope.providerRunId().equals(fix.providerRunId())
                && Integer.valueOf(scope.runAttempt()).equals(fix.runAttempt());
    }

    private static DraftPrPreviewException mapAiFailure(RuntimeException failure) {
        if (failure instanceof GitCiReadException controlled
                && controlled.status() == HttpStatus.TOO_MANY_REQUESTS) {
            long retry = controlled.retryAfterSeconds() == null ? 60L : controlled.retryAfterSeconds();
            return DraftPrPreviewException.aiRateLimited(Math.clamp(retry, 1L, 3600L));
        }
        if (failure instanceof ResponseStatusException spring
                && spring.getStatusCode().value() == 429) {
            return DraftPrPreviewException.aiRateLimited(parseRetry(
                    spring.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)));
        }
        return DraftPrPreviewException.aiUnavailable();
    }

    private static long parseRetry(String value) {
        if (value == null) {
            return 60L;
        }
        try {
            return Math.clamp(Long.parseLong(value), 1L, 3600L);
        } catch (NumberFormatException invalid) {
            return 60L;
        }
    }
}

record DraftPrPreviewResult(UUID id, String digest, String diff, List<String> files,
        String branch, String baseSha, Instant expiresAt) {
    DraftPrPreviewResult {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(diff, "diff");
        files = List.copyOf(Objects.requireNonNull(files, "files"));
        Objects.requireNonNull(branch, "branch");
        Objects.requireNonNull(baseSha, "baseSha");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }

    @Override
    public String toString() {
        return "Draft PR preview " + id;
    }
}
