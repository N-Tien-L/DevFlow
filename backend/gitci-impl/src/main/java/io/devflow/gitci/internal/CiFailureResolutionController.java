package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.gitci.api.CiFailureResolution;
import io.devflow.gitci.api.CiFailureResolutionApproval;
import io.devflow.gitci.api.CiFailureResolutionPage;
import io.devflow.gitci.api.CiFailureResolutionRequest;
import io.devflow.gitci.api.CiFailureResolutionView;
import io.devflow.gitci.internal.CiFailureResolutionStore.Actor;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * How a CI failure was solved: a member writes it, an owner or admin approves it, and similar failures show it.
 *
 * <p>Auth is asked before the transaction and never inside it. Logs and counters hold IDs and codes, never the text.
 */
@RestController
@RequestMapping("/api/v1/gitci/workspaces/{workspaceId}")
class CiFailureResolutionController {
    private static final Logger log = LoggerFactory.getLogger(CiFailureResolutionController.class);
    private static final Set<String> ADMIN_ROLES = Set.of("OWNER", "ADMIN");
    private final AuthApi auth;
    private final GitCiReadRateLimiter reads;
    private final GitCiReadRateLimiter writeUsers;
    private final GitCiReadRateLimiter writeWorkspaces;
    private final CiFailureResolutionStore store;
    private final CiClusterDatabase database;
    private final MeterRegistry metrics;
    private final boolean enabled;

    CiFailureResolutionController(AuthApi auth, GitCiReadRateLimiter reads, CiFailureResolutionStore store,
            CiClusterDatabase database, MeterRegistry metrics,
            @Value("${devflow.gitci.resolutions.enabled:false}") boolean enabled,
            @Value("${devflow.gitci.resolutions.write-capacity:20}") long userCapacity,
            @Value("${devflow.gitci.resolutions.workspace-write-capacity:60}") long workspaceCapacity,
            @Value("${devflow.gitci.resolutions.write-refill-seconds:60}") long refillSeconds) {
        this.auth = auth;
        this.reads = reads;
        this.writeUsers = new GitCiReadRateLimiter(userCapacity, refillSeconds);
        this.writeWorkspaces = new GitCiReadRateLimiter(workspaceCapacity, refillSeconds);
        this.store = store;
        this.database = database;
        this.metrics = metrics;
        this.enabled = enabled;
    }

    @GetMapping("/failures/{failureId}/resolution")
    ResponseEntity<CiFailureResolutionView> read(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("failureId") UUID failureId) {
        return answer("read", () -> {
            Actor actor = member(workspaceId, reads);
            if (!enabled) return ok(CiFailureResolutionView.disabled());
            requireDatabase();
            return ok(store.view(workspaceId, failureId, actor.admin()));
        });
    }

    @PutMapping("/failures/{failureId}/resolution")
    ResponseEntity<CiFailureResolution> confirm(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("failureId") UUID failureId, @RequestBody CiFailureResolutionRequest request) {
        return answer("confirm", () -> {
            Actor actor = member(workspaceId, writeUsers);
            requireWritable(workspaceId);
            if (request.version() != null) requireVersion(request.version());
            String summary = CiResolutionText.clean(request.summary());
            var stored = store.confirm(workspaceId, failureId, actor, summary, request.version());
            audit("confirm", actor, workspaceId, failureId);
            return ok(stored);
        });
    }

    @PostMapping("/failures/{failureId}/resolution/approval")
    ResponseEntity<CiFailureResolution> approve(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("failureId") UUID failureId, @RequestBody CiFailureResolutionApproval request) {
        return answer("approve", () -> {
            Actor actor = admin(workspaceId, writeUsers);
            requireWritable(workspaceId);
            requireVersion(request.version());
            var stored = store.approve(workspaceId, failureId, actor.userId(), request.version());
            audit("approve", actor, workspaceId, failureId);
            return ok(stored);
        });
    }

    @DeleteMapping("/failures/{failureId}/resolution")
    ResponseEntity<Void> withdraw(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("failureId") UUID failureId, @RequestParam(name = "version", required = false) Integer version) {
        return answer("withdraw", () -> {
            Actor actor = member(workspaceId, writeUsers);
            requireWritable(workspaceId);
            if (version != null) requireVersion(version);
            if (store.withdraw(workspaceId, failureId, actor, version)) audit("withdraw", actor, workspaceId, failureId);
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore().cachePrivate()).build();
        });
    }

    @GetMapping("/failure-resolutions")
    ResponseEntity<CiFailureResolutionPage> waiting(@PathVariable("workspaceId") UUID workspaceId) {
        return answer("list", () -> {
            admin(workspaceId, reads);
            if (!enabled) return ok(CiFailureResolutionPage.disabled());
            requireDatabase();
            return ok(store.waiting(workspaceId));
        });
    }

    private Actor member(UUID workspaceId, GitCiReadRateLimiter limit) {
        UUID userId = GitCiReadService.requireUserId();
        limit.check(userId);
        String role;
        try {
            role = auth.findWorkspacesForUser(userId).stream().filter(workspace -> workspaceId.equals(workspace.id()))
                    .findFirst().orElseThrow(GitCiReadException::workspaceNotFound).role();
        } catch (GitCiReadException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw GitCiReadException.unavailable();
        }
        return new Actor(userId, role != null && ADMIN_ROLES.contains(role.toUpperCase(Locale.ROOT)));
    }

    private Actor admin(UUID workspaceId, GitCiReadRateLimiter limit) {
        Actor actor = member(workspaceId, limit);
        if (!actor.admin()) throw GitCiReadException.workspaceAdminRequired();
        return actor;
    }

    private void requireWritable(UUID workspaceId) {
        writeWorkspaces.check(workspaceId);
        if (!enabled) throw GitCiReadException.resolutionsDisabled();
        requireDatabase();
    }

    private void requireDatabase() {
        if (!database.postgres()) throw GitCiReadException.unavailable();
    }

    private static void requireVersion(Integer version) {
        if (version == null || version < 0) {
            throw GitCiReadException.validationFailed("Name the version of the text that you have read.");
        }
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }

    private <T> ResponseEntity<T> answer(String action, Supplier<ResponseEntity<T>> work) {
        String previousMdcUser = MDC.get("userId");
        String result = "error";
        try {
            var response = work.get();
            result = "ok";
            return response;
        } catch (GitCiReadException ex) {
            result = switch (ex.status().value()) {
                case 400 -> "invalid";
                case 401, 403, 404 -> "denied";
                case 409 -> "conflict";
                case 429 -> "rate_limited";
                default -> "error";
            };
            throw ex;
        } catch (DataAccessException | TransactionException | WorkspaceWriteDeniedException ex) {
            log.warn("CI resolution failed action={} exceptionType={}", action, ex.getClass().getSimpleName());
            throw GitCiReadException.unavailable();
        } finally {
            metrics.counter("devflow.gitci.resolutions", "action", action, "result", result).increment();
            GitCiReadService.restoreMdcUser(previousMdcUser);
        }
    }

    private static void audit(String action, Actor actor, UUID workspaceId, UUID failureId) {
        log.info("AUDIT gitci.resolution.{} actorId={} workspaceId={} failureId={}", action, actor.userId(),
                workspaceId, failureId);
    }
}
