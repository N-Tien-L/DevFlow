package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for tasks ordered within their column or board. */
@Repository
public interface TaskRepository extends JpaRepository<TaskEntity, UUID> {

    List<TaskEntity> findByColumn_IdOrderByPositionAscIdAsc(UUID columnId);

    List<TaskEntity> findByColumn_IdAndArchivedFalseOrderByPositionAscIdAsc(UUID columnId);

    @Query("""
            select task from TaskEntity task
            join task.column column
            where column.board.id = :boardId and task.archived = false
            order by column.position asc, column.id asc, task.position asc, task.id asc
            """)
    List<TaskEntity> findByBoardIdInDisplayOrder(@Param("boardId") UUID boardId);

    @Query("""
            select task from TaskEntity task
            where task.column.board.id = :boardId and task.archived = true
            order by task.archivedAt desc, task.id asc
            """)
    Page<TaskEntity> findArchivedByBoardId(@Param("boardId") UUID boardId, Pageable pageable);

    Optional<TaskEntity> findByIdAndColumn_Board_Id(UUID id, UUID boardId);

    @EntityGraph(attributePaths = {"column", "column.board"})
    Page<TaskEntity> findAllByColumn_IdAndArchivedFalse(UUID columnId, Pageable pageable);

    @Query("""
            select column.board.id from TaskEntity task
            join task.column column
            where task.id = :taskId
            """)
    Optional<UUID> findBoardIdByTaskId(@Param("taskId") UUID taskId);

    long countByColumn_Id(UUID columnId);

    @Query("""
            select task from TaskEntity task
            join fetch task.column column
            join fetch column.board board
            where board.workspaceId = :workspaceId and board.archived = false and task.archived = false
            order by board.createdAt asc, board.id asc, column.position asc, column.id asc,
                     task.position asc, task.id asc
            """)
    List<TaskEntity> findActiveByWorkspaceIdInDisplayOrder(@Param("workspaceId") UUID workspaceId);

    @Query("""
            select task from TaskEntity task
            join fetch task.column column
            join fetch column.board board
            where task.id = :taskId
            """)
    Optional<TaskEntity> findTaskWithBoard(@Param("taskId") UUID taskId);

    /**
     * Open, assigned tasks due in {@code [from, to]} on boards that are not archived, earliest first (T-037). The
     * range predicate uses {@code idx_tasks_due_date}; the page size is the caller's limit.
     */
    @Query("""
            select new io.devflow.board.internal.repository.TaskDeadlineRow(
                task.id, board.workspaceId, task.assigneeId, task.dueDate, column.statusCategory)
            from TaskEntity task
            join task.column column
            join column.board board
            where task.dueDate >= :from and task.dueDate <= :to
              and task.assigneeId is not null
              and column.statusCategory <> io.devflow.board.internal.entity.StatusCategory.DONE
              and board.archived = false and task.archived = false
            order by task.dueDate asc, task.id asc
            """)
    List<TaskDeadlineRow> findOpenAssignedDueBetween(
            @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);

    /**
     * Unassigns every task of a deleted user (T-009). Bumps the optimistic-lock version so a client still holding
     * the old assignee cannot write it back.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update TaskEntity task
            set task.assigneeId = null, task.version = task.version + 1, task.updatedAt = :now
            where task.assigneeId = :userId
            """)
    int unassignUser(@Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update TaskEntity task set task.archivedBy = null, task.version = task.version + 1
            where task.archivedBy = :userId
            """)
    int scrubArchiveActor(@Param("userId") UUID userId);
}
