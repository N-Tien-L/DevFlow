package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.gitci.api.CiBoardFailureGroups;
import io.devflow.gitci.api.CiTaskStatus;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The CI state of a task, the question after recovery, and the failures of a board (ci-ai-flow-redesign). */
@RestController
@RequestMapping("/api/v1/gitci/workspaces/{workspaceId}")
class CiTeamController {
    private static final Logger log = LoggerFactory.getLogger(CiTeamController.class);
    private final AuthApi auth;
    private final GitCiReadRateLimiter reads;
    private final GitCiReadRateLimiter writeUsers;
    private final CiTeamReadStore store;
    private final CiFailureResolutionStore fixes;
    private final CiClusterDatabase database;
    private final boolean enabled;

    CiTeamController(AuthApi auth, GitCiReadRateLimiter reads, CiTeamReadStore store, CiFailureResolutionStore fixes,
            CiClusterDatabase database, @Value("${devflow.gitci.resolutions.enabled:false}") boolean enabled,
            @Value("${devflow.gitci.resolutions.write-capacity:20}") long userCapacity,
            @Value("${devflow.gitci.resolutions.write-refill-seconds:60}") long refillSeconds) {
        this.auth = auth;
        this.reads = reads;
        this.writeUsers = new GitCiReadRateLimiter(userCapacity, refillSeconds);
        this.store = store;
        this.fixes = fixes;
        this.database = database;
        this.enabled = enabled;
    }

    @GetMapping("/tasks/{taskId}/ci-status")
    ResponseEntity<CiTaskStatus> status(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("taskId") UUID taskId) {
        return answer(workspaceId, reads, () -> ok(store.status(workspaceId, taskId, enabled)));
    }

    /** Idempotent: a second skip changes nothing. */
    @PostMapping("/failures/{failureId}/fix-prompt/dismissal")
    ResponseEntity<Void> dismiss(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("failureId") UUID failureId) {
        return answer(workspaceId, writeUsers, () -> {
            fixes.dismiss(workspaceId, failureId);
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore().cachePrivate()).build();
        });
    }

    @GetMapping("/boards/{boardId}/failure-groups")
    ResponseEntity<CiBoardFailureGroups> groups(@PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("boardId") UUID boardId, @RequestParam(name = "state", defaultValue = "FAILING") String state,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return answer(workspaceId, reads, () -> {
            if (!state.equals("FAILING") && !state.equals("FIXED") || page < 0 || page > 10_000 || size < 1
                    || size > 50) {
                throw GitCiReadException.validationFailed(
                        "State must be FAILING or FIXED, page 0-10000 and size 1-50.");
            }
            return ok(store.groups(workspaceId, boardId, state.equals("FIXED"), page, size, enabled));
        });
    }

    /** The limit and the membership come before the input and before the database. */
    private <T> T answer(UUID workspaceId, GitCiReadRateLimiter limit, Supplier<T> work) {
        String previousMdcUser = MDC.get("userId");
        try {
            UUID userId = GitCiReadService.requireUserId();
            limit.check(userId);
            boolean member;
            try {
                member = auth.isWorkspaceMember(userId, workspaceId);
            } catch (RuntimeException ex) {
                throw GitCiReadException.unavailable();
            }
            if (!member) throw GitCiReadException.workspaceNotFound();
            if (!database.postgres()) throw GitCiReadException.unavailable();
            return work.get();
        } catch (DataAccessException | TransactionException | WorkspaceWriteDeniedException ex) {
            log.warn("CI team read failed exceptionType={}", ex.getClass().getSimpleName());
            throw GitCiReadException.unavailable();
        } finally {
            GitCiReadService.restoreMdcUser(previousMdcUser);
        }
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }
}
