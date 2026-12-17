package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardDraftSaveReceiptEntity;
import io.devflow.board.internal.entity.BoardDraftSaveReceiptId;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned reviewed-draft save idempotency receipts (T-073). */
@Repository
public interface BoardDraftSaveReceiptRepository
        extends JpaRepository<BoardDraftSaveReceiptEntity, BoardDraftSaveReceiptId> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            delete from BoardDraftSaveReceiptEntity receipt
            where receipt.id.workspaceId = :workspaceId
              and receipt.id.actorId = :actorId
              and receipt.id.idempotencyKey = :idempotencyKey
              and receipt.expiresAt <= :now
            """)
    int deleteExpiredById(
            @Param("workspaceId") UUID workspaceId,
            @Param("actorId") UUID actorId,
            @Param("idempotencyKey") UUID idempotencyKey,
            @Param("now") Instant now);

    @Query("""
            select receipt.id from BoardDraftSaveReceiptEntity receipt
            where receipt.expiresAt < :now
            order by receipt.expiresAt asc
            """)
    List<BoardDraftSaveReceiptId> findExpiredIdsBefore(@Param("now") Instant now, Pageable pageable);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            delete from BoardDraftSaveReceiptEntity receipt
            where receipt.id in :ids
              and receipt.expiresAt < :now
            """)
    int deleteExpiredByIds(
            @Param("ids") Collection<BoardDraftSaveReceiptId> ids,
            @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardDraftSaveReceiptEntity receipt where receipt.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardDraftSaveReceiptEntity receipt where receipt.id.actorId = :actorId")
    int deleteByActorId(@Param("actorId") UUID actorId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardDraftSaveReceiptEntity receipt where receipt.id.workspaceId = :workspaceId")
    int deleteByWorkspaceId(@Param("workspaceId") UUID workspaceId);
}
