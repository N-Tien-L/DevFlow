package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardPlanReceiptEntity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Receipts of reviewed plans. They go with their board through the foreign key. */
@Repository
public interface BoardPlanReceiptRepository extends JpaRepository<BoardPlanReceiptEntity, BoardPlanReceiptEntity.Id> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardPlanReceiptEntity receipt where receipt.createdAt < :before")
    int deleteCreatedBefore(@Param("before") Instant before);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardPlanReceiptEntity receipt where receipt.id.actorId = :actorId")
    int deleteByActorId(@Param("actorId") UUID actorId);
}
