package io.devflow.gitci.internal;

import io.devflow.gitci.api.GitOutboxFailedPageResponse;
import io.devflow.gitci.api.RequeueFailedOutboxRequest;
import io.devflow.gitci.api.RequeueFailedOutboxResponse;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated workspace-admin/ops endpoints for FAILED Git outbox inspection and requeue (T-047). */
@RestController
@RequestMapping("/api/v1/gitci/workspaces/{workspaceId}/outbox")
class GitOutboxOpsController {

    private final GitOutboxOpsService opsService;

    GitOutboxOpsController(GitOutboxOpsService opsService) {
        this.opsService = opsService;
    }

    @GetMapping("/failed")
    GitOutboxFailedPageResponse listFailed(
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "repositoryId", required = false) UUID repositoryId,
            @RequestParam(name = "eventType", required = false) String eventType) {
        return opsService.listFailed(workspaceId, page, size, repositoryId, eventType);
    }

    @PostMapping("/failed/{eventId}/requeue")
    RequeueFailedOutboxResponse requeueById(
            @PathVariable("workspaceId") UUID workspaceId,
            @PathVariable("eventId") UUID eventId) {
        return opsService.requeueById(workspaceId, eventId);
    }

    @PostMapping("/failed/requeue")
    RequeueFailedOutboxResponse requeueByFilter(
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestBody(required = false) RequeueFailedOutboxRequest request) {
        return opsService.requeueByFilter(workspaceId, request);
    }
}
