package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.gitci.api.CiFailureClusterPage;
import io.devflow.gitci.api.CiFailureClusterRequest;
import io.devflow.gitci.api.CiFailureClusterSubmission;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/gitci/failures")
class CiFailureClusterController {
    private static final Logger log = LoggerFactory.getLogger(CiFailureClusterController.class);
    private final AuthApi auth;
    private final GitCiReadRateLimiter reads;
    private final GitCiReadRateLimiter mutationUsers;
    private final GitCiReadRateLimiter mutationWorkspaces;
    private final CiFailureClusterStore store;
    private final CiFailureClusterReadService clusters;
    private final CiFailureClusterWorker worker;
    private final CiClusterDatabase database;

    CiFailureClusterController(AuthApi auth, GitCiReadRateLimiter reads, CiFailureClusterStore store,
                               CiFailureClusterReadService clusters, CiFailureClusterWorker worker,
                               CiClusterDatabase database,
                               @Value("${devflow.gitci.clustering.mutation-capacity:20}") long userCapacity,
                               @Value("${devflow.gitci.clustering.workspace-mutation-capacity:60}") long workspaceCapacity,
                               @Value("${devflow.gitci.clustering.mutation-refill-seconds:60}") long refillSeconds) {
        this.auth = auth;
        this.reads = reads;
        this.mutationUsers = new GitCiReadRateLimiter(userCapacity, refillSeconds);
        this.mutationWorkspaces = new GitCiReadRateLimiter(workspaceCapacity, refillSeconds);
        this.store = store;
        this.clusters = clusters;
        this.worker = worker;
        this.database = database;
    }

    @GetMapping("/clusters")
    ResponseEntity<CiFailureClusterPage> list(
            @RequestParam UUID workspaceId, @RequestParam UUID repositoryId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        String previousMdcUser = MDC.get("userId");
        try {
            UUID userId = GitCiReadService.requireUserId();
            reads.check(userId);
            if (page < 0 || page > 10_000 || size < 1 || size > 50) {
                throw GitCiReadException.validationFailed("Page must be 0–10000 and size must be 1–50.");
            }
            requireMember(userId, workspaceId);
            requireDatabase();
            return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                    .body(clusters.list(workspaceId, repositoryId, page, size));
        } catch (DataAccessException | TransactionException ex) {
            log.warn("CI cluster list database error exceptionType={}", ex.getClass().getSimpleName());
            throw GitCiReadException.clusterUnavailable();
        } finally {
            GitCiReadService.restoreMdcUser(previousMdcUser);
        }
    }

    /** Pending response example: {"failureId":"b12da86d-ea42-4bbf-85f7-dbc604149d07","status":"PENDING"}. */
    @PostMapping("/cluster")
    ResponseEntity<?> submit(@Valid @RequestBody CiFailureClusterRequest request) {
        String previousMdcUser = MDC.get("userId");
        try {
            UUID userId = GitCiReadService.requireUserId();
            mutationUsers.check(userId);
            requireMember(userId, request.workspaceId());
            mutationWorkspaces.check(request.workspaceId());
            requireDatabase();
            var result = store.submit(request, GitCiReadService.correlationId(), worker.enabled());
            if (result.status() == CiFailureClusterSubmission.Status.ASSIGNED) {
                return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(result);
            }
            worker.wake();
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore().cachePrivate())
                    .body(Map.of("failureId", result.failureId(), "status", result.status()));
        } catch (DataAccessException | TransactionException ex) {
            log.warn("CI cluster submission database error exceptionType={}", ex.getClass().getSimpleName());
            throw GitCiReadException.clusterUnavailable();
        } finally {
            GitCiReadService.restoreMdcUser(previousMdcUser);
        }
    }

    private void requireMember(UUID userId, UUID workspaceId) {
        if (!auth.isWorkspaceMember(userId, workspaceId)) throw GitCiReadException.workspaceNotFound();
    }

    private void requireDatabase() {
        if (!database.postgres()) throw GitCiReadException.clusterUnavailable();
    }

}
