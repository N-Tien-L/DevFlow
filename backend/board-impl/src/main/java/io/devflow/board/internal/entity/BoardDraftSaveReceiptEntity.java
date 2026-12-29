package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.domain.Persistable;

/**
 * Board-owned idempotency receipt for {@code POST /api/v1/workspaces/{workspaceId}/boards/from-draft} (T-073).
 *
 * <p>Implements {@link Persistable} so saving a new receipt with an assigned composite primary key always issues
 * a direct {@code INSERT} instead of a {@code SELECT}-then-{@code INSERT} merge, letting PostgreSQL enforce
 * concurrent retry uniqueness atomically.
 */
@Entity
@Table(name = "board_draft_save_receipts")
public class BoardDraftSaveReceiptEntity implements Persistable<BoardDraftSaveReceiptId> {

    @EmbeddedId
    private BoardDraftSaveReceiptId id;

    @Column(name = "request_fingerprint", nullable = false, length = 64)
    private String requestFingerprint;

    @Column(name = "board_id", nullable = false)
    private UUID boardId;

    @Column(name = "created_at", nullable = false, updatable = false)
    @ColumnDefault("CURRENT_TIMESTAMP")
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Transient
    private boolean isNew = true;

    protected BoardDraftSaveReceiptEntity() {
        // Required by JPA.
    }

    public BoardDraftSaveReceiptEntity(
            BoardDraftSaveReceiptId id,
            String requestFingerprint,
            UUID boardId,
            Instant createdAt,
            Instant expiresAt) {
        if (id == null || requestFingerprint == null || boardId == null || expiresAt == null) {
            throw new IllegalArgumentException("id, requestFingerprint, boardId, and expiresAt must not be null");
        }
        this.id = id;
        this.requestFingerprint = requestFingerprint;
        this.boardId = boardId;
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
        this.expiresAt = expiresAt;
        this.isNew = true;
    }

    @PrePersist
    void ensureCreatedAt() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public BoardDraftSaveReceiptId getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public UUID getBoardId() {
        return boardId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
