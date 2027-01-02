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

    /** Same definition as {@link TaskLinkRepository#countActiveBlockersByBlockedTaskIds}: open, unarchived blocker. */
    String ACTIVE_BLOCKER = """
            select 1 from TaskLinkEntity link, TaskEntity blocker
            join blocker.column blockerColumn
            where link.blockedTaskId = task.id
              and blocker.id = link.blockerTaskId
              and blocker.archived = false
              and blockerColumn.statusCategory <> io.devflow.board.internal.entity.StatusCategory.DONE""";

    @Query("""
            select count(task) > 0 from TaskEntity task
            where task.id = :taskId and task.column.board.workspaceId = :workspaceId
            """)
    boolean existsInWorkspace(@Param("taskId") UUID taskId, @Param("workspaceId") UUID workspaceId);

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
    List<TaskEntity> findByIdInAndColumn_Board_Id(java.util.Collection<UUID> ids, UUID boardId);

    @EntityGraph(attributePaths = {"column", "column.board"})
    Page<TaskEntity> findAllByColumn_IdAndArchivedFalse(UUID columnId, Pageable pageable);

    @Query("""
            select column.board.id from TaskEntity task
            join task.column column
            where task.id = :taskId
            """)
    Optional<UUID> findBoardIdByTaskId(@Param("taskId") UUID taskId);

    long countByColumn_Id(UUID columnId);

    /** Where an active column ends. The last position is -1 when it is empty. */
    interface ColumnTail {
        long getTasks();

        int getLastPosition();
    }

    @Query("""
            select count(task) as tasks, coalesce(max(task.position), -1) as lastPosition from TaskEntity task
            where task.column.id = :columnId and task.archived = false
            """)
    ColumnTail findActiveTail(@Param("columnId") UUID columnId);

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

    @EntityGraph(attributePaths = {"column", "column.board"})
    List<TaskEntity> findByIdIn(java.util.Set<UUID> taskIds);

    /**
     * Open, assigned tasks due in {@code [from, to]} on boards that are not archived, earliest first (T-037). The
     * range predicate uses {@code idx_tasks_due_date}; the page size is the caller's limit.
     */
    @Query("""
            select new io.devflow.board.internal.repository.TaskDeadlineRow(
                task.id, board.workspaceId, task.assigneeId, task.dueDate, column.statusCategory,
                task.priority, task.storyPoints,
                case when exists (select link.id from TaskLinkEntity link, TaskEntity blocker
                    join blocker.column blockerColumn
                    where link.blockedTaskId = task.id and blocker.id = link.blockerTaskId
                      and blocker.archived = false
                      and blockerColumn.statusCategory <> io.devflow.board.internal.entity.StatusCategory.DONE)
                    then true else false end)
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
     * Workspace-wide search over active cards (T-055). Exact task-number matches rank first, then most recently
     * updated and task id ascending. {@code taskNumber} is -1 for non-key queries so it never matches.
     */
    @Query(value = """
            select new io.devflow.board.internal.repository.TaskSearchRow(
                task.id, board.workspaceId, board.id, board.name, task.taskNumber, task.title,
                column.statusCategory, task.priority, task.dueDate, task.updatedAt)
            from TaskEntity task
            join task.column column
            join column.board board
            where board.workspaceId = :workspaceId
              and board.archived = false
              and task.archived = false
              and (task.taskNumber = :taskNumber
                   or lower(task.title) like :pattern escape '\\'
                   or lower(task.description) like :pattern escape '\\')
            order by case when task.taskNumber = :taskNumber then 0 else 1 end asc,
                     task.updatedAt desc, task.id asc
            """)
    Page<TaskSearchRow> searchActiveWorkspaceTasks(
            @Param("workspaceId") UUID workspaceId,
            @Param("taskNumber") int taskNumber,
            @Param("pattern") String pattern,
            Pageable pageable);

    /** The caller's active assignments in authorized workspaces, due date ascending (nulls last), id ascending. */
    @Query(value = """
            select new io.devflow.board.internal.repository.MyTaskRow(
                task.id, task.taskNumber, task.title, column.id, board.id, board.name, board.workspaceId,
                column.statusCategory, task.priority, task.dueDate)
            from TaskEntity task
            join task.column column
            join column.board board
            where (task.assigneeId = :assigneeId
                   or exists (select 1 from TaskAssigneeEntity ta
                              where ta.id.taskId = task.id and ta.id.userId = :assigneeId))
              and board.workspaceId in :workspaceIds
              and board.archived = false
              and task.archived = false
              and (:status is null or column.statusCategory = :status)
              and (:priority is null or task.priority = :priority)
              and (:dateFilter = 0 or (task.dueDate is not null
                   and task.dueDate >= :dueFrom and task.dueDate < :dueToExclusive))
              and (:blockedFilter = 0
                   or (:blockedFilter = 1 and exists (""" + ACTIVE_BLOCKER + """
                   ))
                   or (:blockedFilter = 2 and not exists (""" + ACTIVE_BLOCKER + """
                   )))
            order by case when task.dueDate is null then 1 else 0 end asc,
                     task.dueDate asc, task.id asc
            """)
    Page<MyTaskRow> findMyTasksByDueDateAsc(
            @Param("assigneeId") UUID assigneeId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("status") io.devflow.board.internal.entity.StatusCategory status,
            @Param("priority") io.devflow.board.internal.entity.TaskPriority priority,
            @Param("dueFrom") Instant dueFrom,
            @Param("dueToExclusive") Instant dueToExclusive,
            @Param("dateFilter") int dateFilter,
            @Param("blockedFilter") int blockedFilter,
            Pageable pageable);

    /** Due date descending, nulls last, id ascending. */
    @Query(value = """
            select new io.devflow.board.internal.repository.MyTaskRow(
                task.id, task.taskNumber, task.title, column.id, board.id, board.name, board.workspaceId,
                column.statusCategory, task.priority, task.dueDate)
            from TaskEntity task
            join task.column column
            join column.board board
            where (task.assigneeId = :assigneeId
                   or exists (select 1 from TaskAssigneeEntity ta
                              where ta.id.taskId = task.id and ta.id.userId = :assigneeId))
              and board.workspaceId in :workspaceIds
              and board.archived = false
              and task.archived = false
              and (:status is null or column.statusCategory = :status)
              and (:priority is null or task.priority = :priority)
              and (:dateFilter = 0 or (task.dueDate is not null
                   and task.dueDate >= :dueFrom and task.dueDate < :dueToExclusive))
              and (:blockedFilter = 0
                   or (:blockedFilter = 1 and exists (""" + ACTIVE_BLOCKER + """
                   ))
                   or (:blockedFilter = 2 and not exists (""" + ACTIVE_BLOCKER + """
                   )))
            order by case when task.dueDate is null then 1 else 0 end asc,
                     task.dueDate desc, task.id asc
            """)
    Page<MyTaskRow> findMyTasksByDueDateDesc(
            @Param("assigneeId") UUID assigneeId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("status") io.devflow.board.internal.entity.StatusCategory status,
            @Param("priority") io.devflow.board.internal.entity.TaskPriority priority,
            @Param("dueFrom") Instant dueFrom,
            @Param("dueToExclusive") Instant dueToExclusive,
            @Param("dateFilter") int dateFilter,
            @Param("blockedFilter") int blockedFilter,
            Pageable pageable);

    /** Priority ascending (LOW to URGENT), id ascending. */
    @Query(value = """
            select new io.devflow.board.internal.repository.MyTaskRow(
                task.id, task.taskNumber, task.title, column.id, board.id, board.name, board.workspaceId,
                column.statusCategory, task.priority, task.dueDate)
            from TaskEntity task
            join task.column column
            join column.board board
            where (task.assigneeId = :assigneeId
                   or exists (select 1 from TaskAssigneeEntity ta
                              where ta.id.taskId = task.id and ta.id.userId = :assigneeId))
              and board.workspaceId in :workspaceIds
              and board.archived = false
              and task.archived = false
              and (:status is null or column.statusCategory = :status)
              and (:priority is null or task.priority = :priority)
              and (:dateFilter = 0 or (task.dueDate is not null
                   and task.dueDate >= :dueFrom and task.dueDate < :dueToExclusive))
              and (:blockedFilter = 0
                   or (:blockedFilter = 1 and exists (""" + ACTIVE_BLOCKER + """
                   ))
                   or (:blockedFilter = 2 and not exists (""" + ACTIVE_BLOCKER + """
                   )))
            order by case when task.priority = io.devflow.board.internal.entity.TaskPriority.LOW then 0
                          when task.priority = io.devflow.board.internal.entity.TaskPriority.MEDIUM then 1
                          when task.priority = io.devflow.board.internal.entity.TaskPriority.HIGH then 2
                          else 3 end asc,
                     task.id asc
            """)
    Page<MyTaskRow> findMyTasksByPriorityAsc(
            @Param("assigneeId") UUID assigneeId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("status") io.devflow.board.internal.entity.StatusCategory status,
            @Param("priority") io.devflow.board.internal.entity.TaskPriority priority,
            @Param("dueFrom") Instant dueFrom,
            @Param("dueToExclusive") Instant dueToExclusive,
            @Param("dateFilter") int dateFilter,
            @Param("blockedFilter") int blockedFilter,
            Pageable pageable);

    /** Priority descending (URGENT to LOW), id ascending. */
    @Query(value = """
            select new io.devflow.board.internal.repository.MyTaskRow(
                task.id, task.taskNumber, task.title, column.id, board.id, board.name, board.workspaceId,
                column.statusCategory, task.priority, task.dueDate)
            from TaskEntity task
            join task.column column
            join column.board board
            where (task.assigneeId = :assigneeId
                   or exists (select 1 from TaskAssigneeEntity ta
                              where ta.id.taskId = task.id and ta.id.userId = :assigneeId))
              and board.workspaceId in :workspaceIds
              and board.archived = false
              and task.archived = false
              and (:status is null or column.statusCategory = :status)
              and (:priority is null or task.priority = :priority)
              and (:dateFilter = 0 or (task.dueDate is not null
                   and task.dueDate >= :dueFrom and task.dueDate < :dueToExclusive))
              and (:blockedFilter = 0
                   or (:blockedFilter = 1 and exists (""" + ACTIVE_BLOCKER + """
                   ))
                   or (:blockedFilter = 2 and not exists (""" + ACTIVE_BLOCKER + """
                   )))
            order by case when task.priority = io.devflow.board.internal.entity.TaskPriority.LOW then 3
                          when task.priority = io.devflow.board.internal.entity.TaskPriority.MEDIUM then 2
                          when task.priority = io.devflow.board.internal.entity.TaskPriority.HIGH then 1
                          else 0 end asc,
                     task.id asc
            """)
    Page<MyTaskRow> findMyTasksByPriorityDesc(
            @Param("assigneeId") UUID assigneeId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("status") io.devflow.board.internal.entity.StatusCategory status,
            @Param("priority") io.devflow.board.internal.entity.TaskPriority priority,
            @Param("dueFrom") Instant dueFrom,
            @Param("dueToExclusive") Instant dueToExclusive,
            @Param("dateFilter") int dateFilter,
            @Param("blockedFilter") int blockedFilter,
            Pageable pageable);

    /** Status ascending (TODO to DONE), id ascending. */
    @Query(value = """
            select new io.devflow.board.internal.repository.MyTaskRow(
                task.id, task.taskNumber, task.title, column.id, board.id, board.name, board.workspaceId,
                column.statusCategory, task.priority, task.dueDate)
            from TaskEntity task
            join task.column column
            join column.board board
            where (task.assigneeId = :assigneeId
                   or exists (select 1 from TaskAssigneeEntity ta
                              where ta.id.taskId = task.id and ta.id.userId = :assigneeId))
              and board.workspaceId in :workspaceIds
              and board.archived = false
              and task.archived = false
              and (:status is null or column.statusCategory = :status)
              and (:priority is null or task.priority = :priority)
              and (:dateFilter = 0 or (task.dueDate is not null
                   and task.dueDate >= :dueFrom and task.dueDate < :dueToExclusive))
              and (:blockedFilter = 0
                   or (:blockedFilter = 1 and exists (""" + ACTIVE_BLOCKER + """
                   ))
                   or (:blockedFilter = 2 and not exists (""" + ACTIVE_BLOCKER + """
                   )))
            order by case when column.statusCategory = io.devflow.board.internal.entity.StatusCategory.TODO then 0
                          when column.statusCategory = io.devflow.board.internal.entity.StatusCategory.IN_PROGRESS then 1
                          when column.statusCategory = io.devflow.board.internal.entity.StatusCategory.IN_REVIEW then 2
                          else 3 end asc,
                     task.id asc
            """)
    Page<MyTaskRow> findMyTasksByStatusAsc(
            @Param("assigneeId") UUID assigneeId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("status") io.devflow.board.internal.entity.StatusCategory status,
            @Param("priority") io.devflow.board.internal.entity.TaskPriority priority,
            @Param("dueFrom") Instant dueFrom,
            @Param("dueToExclusive") Instant dueToExclusive,
            @Param("dateFilter") int dateFilter,
            @Param("blockedFilter") int blockedFilter,
            Pageable pageable);

    /** Status descending (DONE to TODO), id ascending. */
    @Query(value = """
            select new io.devflow.board.internal.repository.MyTaskRow(
                task.id, task.taskNumber, task.title, column.id, board.id, board.name, board.workspaceId,
                column.statusCategory, task.priority, task.dueDate)
            from TaskEntity task
            join task.column column
            join column.board board
            where (task.assigneeId = :assigneeId
                   or exists (select 1 from TaskAssigneeEntity ta
                              where ta.id.taskId = task.id and ta.id.userId = :assigneeId))
              and board.workspaceId in :workspaceIds
              and board.archived = false
              and task.archived = false
              and (:status is null or column.statusCategory = :status)
              and (:priority is null or task.priority = :priority)
              and (:dateFilter = 0 or (task.dueDate is not null
                   and task.dueDate >= :dueFrom and task.dueDate < :dueToExclusive))
              and (:blockedFilter = 0
                   or (:blockedFilter = 1 and exists (""" + ACTIVE_BLOCKER + """
                   ))
                   or (:blockedFilter = 2 and not exists (""" + ACTIVE_BLOCKER + """
                   )))
            order by case when column.statusCategory = io.devflow.board.internal.entity.StatusCategory.TODO then 3
                          when column.statusCategory = io.devflow.board.internal.entity.StatusCategory.IN_PROGRESS then 2
                          when column.statusCategory = io.devflow.board.internal.entity.StatusCategory.IN_REVIEW then 1
                          else 0 end asc,
                     task.id asc
            """)
    Page<MyTaskRow> findMyTasksByStatusDesc(
            @Param("assigneeId") UUID assigneeId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("status") io.devflow.board.internal.entity.StatusCategory status,
            @Param("priority") io.devflow.board.internal.entity.TaskPriority priority,
            @Param("dueFrom") Instant dueFrom,
            @Param("dueToExclusive") Instant dueToExclusive,
            @Param("dateFilter") int dateFilter,
            @Param("blockedFilter") int blockedFilter,
            Pageable pageable);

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

    @Query("""
            select task from TaskEntity task
            join fetch task.column column
            where column.board.id = :boardId
              and task.archived = false
              and task.sprintId is null
            order by case when task.backlogRank is null then 1 else 0 end asc,
                     task.backlogRank asc,
                     task.createdAt asc,
                     task.id asc
            """)
    List<TaskEntity> findActiveBacklogByBoardId(@Param("boardId") UUID boardId);

    @Query("""
            select max(task.backlogRank) from TaskEntity task
            join task.column column
            where column.board.id = :boardId
              and task.archived = false
              and task.sprintId is null
              and task.backlogRank is not null
            """)
    Optional<String> findMaxActiveBacklogRankByBoardId(@Param("boardId") UUID boardId);

    @Query("""
            select task from TaskEntity task
            join fetch task.column column
            where column.board.id = :boardId
              and task.archived = false
              and task.sprintId = :sprintId
            order by case when task.backlogRank is null then 1 else 0 end asc,
                     task.backlogRank asc,
                     column.position asc,
                     task.position asc,
                     task.id asc
            """)
    List<TaskEntity> findActiveByBoardIdAndSprintId(
            @Param("boardId") UUID boardId,
            @Param("sprintId") UUID sprintId);

    @Query("""
            select task from TaskEntity task
            join fetch task.column column
            where column.board.id = :boardId
              and task.archived = false
              and task.sprintId in :sprintIds
            order by case when task.backlogRank is null then 1 else 0 end asc,
                     task.backlogRank asc,
                     column.position asc,
                     task.position asc,
                     task.id asc
            """)
    List<TaskEntity> findActiveByBoardIdAndSprintIdIn(
            @Param("boardId") UUID boardId,
            @Param("sprintIds") java.util.Collection<UUID> sprintIds);

    @Query("""
            select task from TaskEntity task
            join fetch task.column column
            where column.board.id = :boardId
              and task.id in :taskIds
            """)
    List<TaskEntity> findAllByBoardIdAndIdIn(
            @Param("boardId") UUID boardId,
            @Param("taskIds") java.util.Collection<UUID> taskIds);
}
