package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.CommentMentionEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for validated comment mentions. */
@Repository
public interface CommentMentionRepository extends JpaRepository<CommentMentionEntity, UUID> {

    List<CommentMentionEntity> findAllByComment_IdIn(Collection<UUID> commentIds);

    @Modifying(flushAutomatically = true)
    @Query("delete from CommentMentionEntity mention where mention.comment.id = :commentId")
    int deleteByCommentId(@Param("commentId") UUID commentId);

    /** Removes a deleted user's mention references (T-009/T-056); comments and their text stay with the workspace. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from CommentMentionEntity mention where mention.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
