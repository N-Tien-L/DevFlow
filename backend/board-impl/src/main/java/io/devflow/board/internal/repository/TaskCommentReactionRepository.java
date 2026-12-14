package io.devflow.board.internal.repository;

import io.devflow.board.api.CommentReactionEmoji;
import io.devflow.board.internal.entity.TaskCommentReactionEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned task comment emoji reactions (T-077). */
@Repository
public interface TaskCommentReactionRepository extends JpaRepository<TaskCommentReactionEntity, UUID> {

    boolean existsByCommentIdAndUserIdAndEmoji(UUID commentId, UUID userId, CommentReactionEmoji emoji);

    @Query("""
            select new io.devflow.board.internal.repository.CommentReactionAggregateRow(
                r.commentId,
                r.emoji,
                count(r),
                sum(case when r.userId = :viewerId then 1L else 0L end))
            from TaskCommentReactionEntity r
            where r.commentId in :commentIds
            group by r.commentId, r.emoji
            """)
    List<CommentReactionAggregateRow> aggregateByCommentIds(
            @Param("commentIds") Collection<UUID> commentIds,
            @Param("viewerId") UUID viewerId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskCommentReactionEntity r
            where r.commentId = :commentId and r.userId = :userId and r.emoji = :emoji
            """)
    int deleteByCommentIdAndUserIdAndEmoji(
            @Param("commentId") UUID commentId,
            @Param("userId") UUID userId,
            @Param("emoji") CommentReactionEmoji emoji);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskCommentReactionEntity r where r.commentId = :commentId")
    int deleteByCommentId(@Param("commentId") UUID commentId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskCommentReactionEntity r
            where r.commentId in (select c.id from CommentEntity c where c.task.id = :taskId)
            """)
    int deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskCommentReactionEntity r
            where r.commentId in (select c.id from CommentEntity c where c.task.column.board.id = :boardId)
            """)
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskCommentReactionEntity r
            where r.commentId in (select c.id from CommentEntity c where c.task.column.board.id in :boardIds)
            """)
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);

    /** Removes all comment reactions authored by a deleted user (GDPR user erasure). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TaskCommentReactionEntity r where r.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
