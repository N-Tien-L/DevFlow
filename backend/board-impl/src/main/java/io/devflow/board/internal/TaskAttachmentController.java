package io.devflow.board.internal;

import io.devflow.board.api.ConfirmTaskAttachmentRequest;
import io.devflow.board.api.PresignTaskAttachmentRequest;
import io.devflow.board.api.PresignTaskAttachmentResponse;
import io.devflow.board.api.TaskAttachmentDownloadResponse;
import io.devflow.board.api.TaskAttachmentListResponse;
import io.devflow.board.api.TaskAttachmentResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authenticated endpoints for task file/image attachments via short-lived presigned URLs (T-067). */
@RestController
@RequestMapping("/api/v1")
public class TaskAttachmentController {

    private final TaskAttachmentService attachmentService;

    public TaskAttachmentController(TaskAttachmentService attachmentService) {
        this.attachmentService = attachmentService;
    }

    @PostMapping("/tasks/{taskId}/attachments/presign")
    public ResponseEntity<PresignTaskAttachmentResponse> presignUpload(
            @PathVariable("taskId") UUID taskId,
            @Valid @RequestBody PresignTaskAttachmentRequest request) {
        PresignTaskAttachmentResponse response = attachmentService.presignUpload(taskId, request);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(response);
    }

    @PostMapping("/tasks/{taskId}/attachments")
    public ResponseEntity<TaskAttachmentResponse> confirmUpload(
            @PathVariable("taskId") UUID taskId,
            @Valid @RequestBody ConfirmTaskAttachmentRequest request) {
        TaskAttachmentResponse response = attachmentService.confirmUpload(taskId, request);
        return ResponseEntity.created(URI.create("/api/v1/attachments/" + response.id()))
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(response);
    }

    @GetMapping("/tasks/{taskId}/attachments")
    public ResponseEntity<TaskAttachmentListResponse> listAttachments(@PathVariable("taskId") UUID taskId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(attachmentService.listAttachments(taskId));
    }

    @GetMapping("/attachments/{id}/download")
    public ResponseEntity<TaskAttachmentDownloadResponse> downloadAttachment(
            @PathVariable("id") UUID id,
            @RequestParam(name = "disposition", defaultValue = "attachment") String disposition) {
        boolean inlineRequested = "inline".equalsIgnoreCase(disposition);
        TaskAttachmentDownloadResponse response = attachmentService.getDownloadUrl(id, inlineRequested);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(response);
    }

    @DeleteMapping("/attachments/{id}")
    public ResponseEntity<Void> deleteAttachment(@PathVariable("id") UUID id) {
        attachmentService.deleteAttachment(id);
        return ResponseEntity.noContent().build();
    }
}
