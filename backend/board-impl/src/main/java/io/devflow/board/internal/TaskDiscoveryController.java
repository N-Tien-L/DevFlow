package io.devflow.board.internal;

import io.devflow.board.api.MyTaskPageResponse;
import io.devflow.board.api.WorkspaceTaskSearchPageResponse;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only workspace search and caller-assignment endpoints (T-055). */
@RestController
@RequestMapping("/api/v1")
public class TaskDiscoveryController {

    private final TaskDiscoveryService discoveryService;

    public TaskDiscoveryController(TaskDiscoveryService discoveryService) {
        this.discoveryService = discoveryService;
    }

    @GetMapping("/workspaces/{workspaceId}/tasks/search")
    public ResponseEntity<WorkspaceTaskSearchPageResponse> search(
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestParam(name = "q", required = false) String query,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(discoveryService.search(workspaceId, query, page, size));
    }

    @GetMapping("/tasks/me")
    public ResponseEntity<MyTaskPageResponse> myTasks(
            @RequestParam(name = "workspaceId", required = false) UUID workspaceId,
            @RequestParam(name = "priority", required = false) String priority,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "dueFrom", required = false) String dueFrom,
            @RequestParam(name = "dueTo", required = false) String dueTo,
            @RequestParam(name = "timeZone", required = false) String timeZone,
            @RequestParam(name = "blocked", required = false) String blocked,
            @RequestParam(name = "sort", required = false, defaultValue = "dueDate") String sort,
            @RequestParam(name = "direction", required = false, defaultValue = "asc") String direction,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(discoveryService.myTasks(workspaceId, priority, status, dueFrom, dueTo, timeZone, blocked,
                        sort, direction, page, size));
    }
}
