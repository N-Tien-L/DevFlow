package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/**
 * Board-owned metadata row for a task file/image attachment (T-067).
 *
 * <p>Rows start in {@link TaskAttachmentStatus#PENDING} during presign with a short {@code expiresAt}
 * reservation, then transition to {@link TaskAttachmentStatus#READY} after magic-byte and size verification.
 */
@Entity
@Table(name = "task_attachments")
public class TaskAttachmentEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "object_key", nullable = false, unique = true, length = 512)
    private String objectKey;

    @Column(name = "original_filename", nullable = false, length = 255)
    private String originalFilename;

    @Column(name = "content_type", nullable = false, length = 127)
    private String contentType;

    @Column(name = "byte_size", nullable = false)
    private long byteSize;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TaskAttachmentStatus status;

    @Column(name = "uploader_id", nullable = false)
    private UUID uploaderId;

    @Column(name = "expires_at")
    private Instant expiresAt;

    /** Set by one bulk update when the comment is created. */
    @Column(name = "comment_id")
    private UUID commentId;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TaskAttachmentEntity() {
        // Required by JPA.
    }

    public TaskAttachmentEntity(
            UUID id,
            UUID taskId,
            UUID workspaceId,
            String objectKey,
            String originalFilename,
            String contentType,
            long byteSize,
            TaskAttachmentStatus status,
            UUID uploaderId,
            Instant expiresAt,
            Instant createdAt) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        this.objectKey = Objects.requireNonNull(objectKey, "objectKey must not be null");
        this.originalFilename = Objects.requireNonNull(originalFilename, "originalFilename must not be null");
        this.contentType = Objects.requireNonNull(contentType, "contentType must not be null");
        if (byteSize <= 0) {
            throw new IllegalArgumentException("byteSize must be positive");
        }
        this.byteSize = byteSize;
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.uploaderId = Objects.requireNonNull(uploaderId, "uploaderId must not be null");
        this.expiresAt = expiresAt;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    /** {@code confirmedKey} holds the copy of the confirm that won. No other confirm ever writes to it. */
    public void markReady(String confirmedKey) {
        this.objectKey = Objects.requireNonNull(confirmedKey, "confirmedKey must not be null");
        this.status = TaskAttachmentStatus.READY;
        this.expiresAt = null;
    }

    public UUID getId() {
        return id;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public String getContentType() {
        return contentType;
    }

    public long getByteSize() {
        return byteSize;
    }

    public TaskAttachmentStatus getStatus() {
        return status;
    }

    public UUID getCommentId() {
        return commentId;
    }

    public UUID getUploaderId() {
        return uploaderId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
