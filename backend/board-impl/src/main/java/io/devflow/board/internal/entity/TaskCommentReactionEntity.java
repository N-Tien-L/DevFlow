package io.devflow.board.internal.entity;

import io.devflow.board.api.CommentReactionEmoji;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * Board-owned emoji reaction left by a workspace member on a task comment (T-077).
 *
 * <p>{@code userId} is a soft reference to Auth's user table and is deleted on GDPR user erasure.
 */
@Entity
@Table(
        name = "task_comment_reactions",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_task_comment_reaction",
                columnNames = {"comment_id", "user_id", "emoji"}))
@EntityListeners(AuditingEntityListener.class)
public class TaskCommentReactionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "comment_id", nullable = false, updatable = false)
    private UUID commentId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "emoji", nullable = false, length = 32, updatable = false)
    private CommentReactionEmoji emoji;

    @CreatedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TaskCommentReactionEntity() {
        // Required by JPA.
    }

    public TaskCommentReactionEntity(UUID commentId, UUID userId, CommentReactionEmoji emoji) {
        this.commentId = Objects.requireNonNull(commentId, "commentId must not be null");
        this.userId = Objects.requireNonNull(userId, "userId must not be null");
        this.emoji = Objects.requireNonNull(emoji, "emoji must not be null");
    }

    @PrePersist
    void ensureCreatedAtOnInsert() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getCommentId() {
        return commentId;
    }

    public UUID getUserId() {
        return userId;
    }

    public CommentReactionEmoji getEmoji() {
        return emoji;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
