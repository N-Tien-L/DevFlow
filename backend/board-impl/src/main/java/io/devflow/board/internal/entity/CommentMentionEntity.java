package io.devflow.board.internal.entity;

import io.devflow.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.util.UUID;

/**
 * A validated mention inside one task comment. {@code userId} is a soft reference owned by Auth; the range indexes
 * the sanitized comment content in UTF-16 units so the client can highlight the intended token.
 */
@Entity
@Table(name = "task_comment_mentions", uniqueConstraints = @UniqueConstraint(
        name = "uq_task_comment_mentions_comment_user", columnNames = {"comment_id", "user_id"}))
public class CommentMentionEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "comment_id", nullable = false)
    private CommentEntity comment;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "start_offset", nullable = false)
    private int startOffset;

    @Column(name = "end_offset", nullable = false)
    private int endOffset;

    protected CommentMentionEntity() {
        // Required by JPA.
    }

    public CommentMentionEntity(UUID userId, int startOffset, int endOffset) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        this.userId = userId;
        this.startOffset = startOffset;
        this.endOffset = endOffset;
    }

    public CommentEntity getComment() {
        return comment;
    }

    void attachToComment(CommentEntity comment) {
        if (comment == null) {
            throw new IllegalArgumentException("comment must not be null");
        }
        this.comment = comment;
    }

    public UUID getUserId() {
        return userId;
    }

    public int getStartOffset() {
        return startOffset;
    }

    public int getEndOffset() {
        return endOffset;
    }
}
