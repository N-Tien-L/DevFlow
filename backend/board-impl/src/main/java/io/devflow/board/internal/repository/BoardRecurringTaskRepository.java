package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardRecurringTaskEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned recurring task schedules (T-075). */
@Repository
public interface BoardRecurringTaskRepository extends JpaRepository<BoardRecurringTaskEntity, UUID> {

    List<BoardRecurringTaskEntity> findByBoardIdOrderByCreatedAtAscIdAsc(UUID boardId);

    Optional<BoardRecurringTaskEntity> findByIdAndBoardId(UUID id, UUID boardId);

    long countByBoardId(UUID boardId);

    record DueScheduleCandidate(UUID id, UUID boardId, Instant nextRunAt) {
    }

    @Query("select r.boardId from BoardRecurringTaskEntity r where r.id = :id")
    Optional<UUID> findBoardIdById(@Param("id") UUID id);

    @Query("""
            select new io.devflow.board.internal.repository.BoardRecurringTaskRepository$DueScheduleCandidate(
                r.id, r.boardId, r.nextRunAt)
            from BoardRecurringTaskEntity r
            join BoardEntity b on b.id = r.boardId
            where r.enabled = true
              and b.archived = false
              and r.nextRunAt <= :now
            order by r.nextRunAt asc, r.id asc
            """)
    List<DueScheduleCandidate> findDueEnabledCandidates(@Param("now") Instant now, Pageable pageable);

    @Query("""
            select new io.devflow.board.internal.repository.BoardRecurringTaskRepository$DueScheduleCandidate(
                r.id, r.boardId, r.nextRunAt)
            from BoardRecurringTaskEntity r
            join BoardEntity b on b.id = r.boardId
            where r.enabled = true
              and b.archived = false
              and r.nextRunAt <= :now
              and (r.nextRunAt > :afterNextRunAt
                   or (r.nextRunAt = :afterNextRunAt and r.id > :afterId))
            order by r.nextRunAt asc, r.id asc
            """)
    List<DueScheduleCandidate> findDueEnabledCandidatesAfter(
            @Param("now") Instant now,
            @Param("afterNextRunAt") Instant afterNextRunAt,
            @Param("afterId") UUID afterId,
            Pageable pageable);

    /**
     * Claims a due recurring schedule row with {@code FOR UPDATE SKIP LOCKED}, returning empty
     * immediately when another worker holds the row.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select r from BoardRecurringTaskEntity r where r.id = :id")
    Optional<BoardRecurringTaskEntity> claimForUpdate(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("update BoardRecurringTaskEntity r set r.templateId = null where r.templateId = :templateId")
    int clearTemplateReference(@Param("templateId") UUID templateId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BoardRecurringTaskEntity r set r.createdBy = :replacement where r.createdBy = :userId")
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BoardRecurringTaskEntity r set r.assigneeId = null where r.assigneeId = :userId")
    int unassignUser(@Param("userId") UUID userId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardRecurringTaskEntity r where r.columnId = :columnId")
    int deleteByColumnId(@Param("columnId") UUID columnId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardRecurringTaskEntity r where r.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardRecurringTaskEntity r where r.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
