package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/**
 * Durable Board-owned outbox row for object storage deletion (T-067).
 *
 * <p>Enqueued inside the database transaction that deletes an attachment, task, board, or workspace,
 * then executed outside any database transaction with exponential retry on transient storage failures.
 */
@Entity
@Table(name = "attachment_deletion_outbox")
public class AttachmentDeletionOutboxEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "object_key", nullable = false, length = 512, updatable = false)
    private String objectKey;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @ColumnDefault("0")
    @Column(name = "attempts", nullable = false)
    private int attempts;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "last_error", length = 120)
    private String lastError;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AttachmentDeletionOutboxEntity() {
        // Required by JPA.
    }

    public AttachmentDeletionOutboxEntity(String objectKey, UUID workspaceId, Instant now) {
        this(objectKey, workspaceId, now, now);
    }

    public AttachmentDeletionOutboxEntity(String objectKey, UUID workspaceId, Instant now, Instant nextAttemptAt) {
        this.id = UUID.randomUUID();
        this.objectKey = Objects.requireNonNull(objectKey, "objectKey must not be null");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        this.attempts = 0;
        this.nextAttemptAt = Objects.requireNonNull(nextAttemptAt, "nextAttemptAt must not be null");
        this.createdAt = Objects.requireNonNull(now, "now must not be null");
    }

    /** Temporarily moves {@code nextAttemptAt} forward while a worker deletes the object outside a transaction. */
    public void leaseUntil(Instant leaseUntil) {
        this.nextAttemptAt = Objects.requireNonNull(leaseUntil, "leaseUntil must not be null");
    }

    /** Records a failed deletion attempt with exponential backoff; stores only safe exception type name. */
    public void recordFailure(Instant now, Duration delay, String errorType) {
        this.attempts++;
        this.nextAttemptAt = now.plus(delay);
        if (errorType == null || errorType.isBlank()) {
            this.lastError = "StorageError";
        } else {
            this.lastError = errorType.length() > 120 ? errorType.substring(0, 120) : errorType;
        }
    }

    public UUID getId() {
        return id;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public int getAttempts() {
        return attempts;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
