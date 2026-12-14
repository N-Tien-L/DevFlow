package io.devflow.gitci.internal;

import io.devflow.gitci.api.TaskPullRequestDetailsResponse;
import io.devflow.gitci.api.TaskPullRequestListResponse;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}")
class TaskPullRequestController {

    private final TaskPullRequestService pullRequests;

    TaskPullRequestController(TaskPullRequestService pullRequests) {
        this.pullRequests = pullRequests;
    }

    @GetMapping("/pull-request")
    ResponseEntity<TaskPullRequestListResponse> list(
            @PathVariable String workspaceId, @PathVariable String taskId,
            @RequestParam(name = "page", required = false) String page) {
        int pageNumber = parsePage(page);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(pullRequests.list(parseId(workspaceId), parseId(taskId), pageNumber));
    }

    @GetMapping("/pull-requests/{prId}/checks")
    ResponseEntity<TaskPullRequestDetailsResponse> details(
            @PathVariable String workspaceId, @PathVariable String taskId, @PathVariable String prId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(pullRequests.details(parseId(workspaceId), parseId(taskId), parseId(prId)));
    }

    private static UUID parseId(String value) {
        if (!GitCiReadController.STRICT_UUID.matcher(value).matches()) {
            throw GitCiReadException.validationFailed("The request path must contain valid UUIDs.");
        }
        return UUID.fromString(value);
    }

    private static int parsePage(String value) {
        if (value == null) {
            return 0;
        }
        if (!value.matches("[0-9]{1,2}")) {
            throw GitCiReadException.validationFailed("page must be an integer between 0 and 49.");
        }
        int page = Integer.parseInt(value);
        GitCiReadController.validateRange("page", page, 0, TaskPullRequestService.LAST_PAGE);
        return page;
    }
}
