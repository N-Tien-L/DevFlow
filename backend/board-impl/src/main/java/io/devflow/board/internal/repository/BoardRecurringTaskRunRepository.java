package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardRecurringTaskRunEntity;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for idempotent recurring task execution receipts (T-075). */
@Repository
public interface BoardRecurringTaskRunRepository extends JpaRepository<BoardRecurringTaskRunEntity, UUID> {

    boolean existsByRecurringTaskIdAndScheduledFor(UUID recurringTaskId, Instant scheduledFor);

    List<BoardRecurringTaskRunEntity> findByRecurringTaskIdOrderByCreatedAtDescIdDesc(UUID recurringTaskId);

    @Modifying(flushAutomatically = true)
    @Query("update BoardRecurringTaskRunEntity run set run.taskId = null where run.taskId = :taskId")
    int clearTaskReference(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardRecurringTaskRunEntity run where run.recurringTaskId = :recurringTaskId")
    int deleteByRecurringTaskId(@Param("recurringTaskId") UUID recurringTaskId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from BoardRecurringTaskRunEntity run
            where run.recurringTaskId in (
                select s.id from BoardRecurringTaskEntity s where s.columnId = :columnId
            )
            """)
    int deleteByColumnId(@Param("columnId") UUID columnId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from BoardRecurringTaskRunEntity run
            where run.recurringTaskId in (
                select s.id from BoardRecurringTaskEntity s where s.boardId = :boardId
            )
            """)
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from BoardRecurringTaskRunEntity run
            where run.recurringTaskId in (
                select s.id from BoardRecurringTaskEntity s where s.boardId in :boardIds
            )
            """)
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
