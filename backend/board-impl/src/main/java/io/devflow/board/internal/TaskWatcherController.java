package io.devflow.board.internal;

import io.devflow.board.api.TaskWatchersResponse;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated task watcher subscription endpoints (T-065). */
@RestController
@RequestMapping("/api/v1")
public class TaskWatcherController {

    private final TaskWatcherService watcherService;
    private final TaskMutationRequestGuard mutationGuard;

    public TaskWatcherController(
            TaskWatcherService watcherService,
            TaskMutationRequestGuard mutationGuard) {
        this.watcherService = watcherService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/tasks/{taskId}/watchers")
    public TaskWatchersResponse getWatchers(@PathVariable("taskId") UUID taskId) {
        return watcherService.getWatchers(taskId);
    }

    @PostMapping("/tasks/{taskId}/watchers")
    public ResponseEntity<TaskWatchersResponse> subscribe(@PathVariable("taskId") UUID taskId) {
        mutationGuard.authorizeMutation();
        TaskWatcherService.SubscribeResult result = watcherService.subscribe(taskId);
        if (result.created()) {
            return ResponseEntity.created(URI.create("/api/v1/tasks/" + taskId + "/watchers"))
                    .body(result.response());
        }
        return ResponseEntity.ok(result.response());
    }

    @DeleteMapping("/tasks/{taskId}/watchers")
    public ResponseEntity<Void> unsubscribe(@PathVariable("taskId") UUID taskId) {
        mutationGuard.authorizeMutation();
        watcherService.unsubscribe(taskId);
        return ResponseEntity.noContent().build();
    }
}
