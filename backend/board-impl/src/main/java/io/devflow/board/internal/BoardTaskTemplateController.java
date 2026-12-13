package io.devflow.board.internal;

import io.devflow.board.api.CreateTaskFromTemplateRequest;
import io.devflow.board.api.CreateTaskTemplateRequest;
import io.devflow.board.api.TaskResponse;
import io.devflow.board.api.TaskTemplateResponse;
import io.devflow.board.internal.dto.PatchTaskTemplateRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated REST endpoints for board task templates and atomic instantiation (T-075). */
@RestController
@RequestMapping("/api/v1")
public class BoardTaskTemplateController {

    private final BoardTaskTemplateService templateService;
    private final TaskMutationRequestGuard mutationGuard;

    public BoardTaskTemplateController(
            BoardTaskTemplateService templateService,
            TaskMutationRequestGuard mutationGuard) {
        this.templateService = templateService;
        this.mutationGuard = mutationGuard;
    }

    @GetMapping("/boards/{boardId}/task-templates")
    public List<TaskTemplateResponse> listTemplates(@PathVariable("boardId") UUID boardId) {
        return templateService.listTemplates(boardId);
    }

    @PostMapping("/boards/{boardId}/task-templates")
    public ResponseEntity<TaskTemplateResponse> createTemplate(
            @PathVariable("boardId") UUID boardId,
            @Valid @RequestBody CreateTaskTemplateRequest request) {
        mutationGuard.authorizeMutation();
        TaskTemplateResponse created = templateService.createTemplate(boardId, request);
        return ResponseEntity.created(
                URI.create("/api/v1/boards/" + boardId + "/task-templates/" + created.id())).body(created);
    }

    @PatchMapping("/boards/{boardId}/task-templates/{templateId}")
    public TaskTemplateResponse updateTemplate(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("templateId") UUID templateId,
            @RequestBody PatchTaskTemplateRequest request) {
        mutationGuard.authorizeMutation();
        return templateService.updateTemplate(boardId, templateId, request);
    }

    @DeleteMapping("/boards/{boardId}/task-templates/{templateId}")
    public ResponseEntity<Void> deleteTemplate(
            @PathVariable("boardId") UUID boardId,
            @PathVariable("templateId") UUID templateId) {
        mutationGuard.authorizeMutation();
        templateService.deleteTemplate(boardId, templateId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/columns/{columnId}/tasks/from-template")
    public ResponseEntity<TaskResponse> createTaskFromTemplate(
            @PathVariable("columnId") UUID columnId,
            @Valid @RequestBody CreateTaskFromTemplateRequest request) {
        mutationGuard.authorizeMutation();
        TaskResponse task = templateService.createTaskFromTemplate(columnId, request);
        return ResponseEntity.created(URI.create("/api/v1/tasks/" + task.id())).body(task);
    }
}
