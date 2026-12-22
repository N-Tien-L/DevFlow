package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskLinkEntity;
import java.util.Collection;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned directed task dependency links. */
@Repository
public interface TaskLinkRepository extends JpaRepository<TaskLinkEntity, UUID> {

    boolean existsByBlockerTaskIdAndBlockedTaskId(UUID blockerTaskId, UUID blockedTaskId);

    long countByBlockerTaskId(UUID blockerTaskId);

    long countByBlockedTaskId(UUID blockedTaskId);

    Optional<TaskLinkEntity> findByIdAndBoardId(UUID id, UUID boardId);

    @Query("""
            select new io.devflow.board.internal.repository.TaskLinkEdgeRow(
                link.blockerTaskId, link.blockedTaskId)
            from TaskLinkEntity link
            where link.boardId = :boardId
            """)
    List<TaskLinkEdgeRow> findEdgesByBoardId(@Param("boardId") UUID boardId);

    @Query("""
            select new io.devflow.board.internal.repository.TaskBlockedCountRow(
                link.blockedTaskId, count(link.id))
            from TaskLinkEntity link, TaskEntity blocker
            join blocker.column blockerColumn
            where blocker.id = link.blockerTaskId
              and link.blockedTaskId in :taskIds
              and blocker.archived = false
              and blockerColumn.statusCategory <> io.devflow.board.internal.entity.StatusCategory.DONE
            group by link.blockedTaskId
            """)
    List<TaskBlockedCountRow> countActiveBlockersByBlockedTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    @Query("""
            select new io.devflow.board.internal.repository.TaskLinkEdgeRow(
                link.blockerTaskId, link.blockedTaskId)
            from TaskLinkEntity link, TaskEntity blocker
            join blocker.column blockerColumn
            where blocker.id = link.blockerTaskId
              and link.blockedTaskId in :taskIds
              and blocker.archived = false
              and blockerColumn.statusCategory <> io.devflow.board.internal.entity.StatusCategory.DONE
            order by link.createdAt asc, link.id asc
            """)
    List<TaskLinkEdgeRow> findActiveBlockerEdgesByBlockedTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    @Query("""
            select new io.devflow.board.internal.repository.TaskLinkDetailRow(
                link.id, target.id, target.taskNumber, target.title,
                col.id, col.statusCategory, target.issueType, target.storyPoints,
                target.archived, link.createdAt)
            from TaskLinkEntity link, TaskEntity target
            join target.column col
            where target.id = link.blockedTaskId
              and link.blockerTaskId = :taskId
            order by link.createdAt asc, link.id asc
            """)
    List<TaskLinkDetailRow> findBlocksByBlockerTaskId(@Param("taskId") UUID taskId);

    @Query("""
            select new io.devflow.board.internal.repository.TaskLinkDetailRow(
                link.id, blocker.id, blocker.taskNumber, blocker.title,
                col.id, col.statusCategory, blocker.issueType, blocker.storyPoints,
                blocker.archived, link.createdAt)
            from TaskLinkEntity link, TaskEntity blocker
            join blocker.column col
            where blocker.id = link.blockerTaskId
              and link.blockedTaskId = :taskId
            order by link.createdAt asc, link.id asc
            """)
    List<TaskLinkDetailRow> findBlockedByByBlockedTaskId(@Param("taskId") UUID taskId);

    @Query("""
            select distinct blocked.column.id
            from TaskLinkEntity link, TaskEntity blocked
            where blocked.id = link.blockedTaskId
              and link.blockerTaskId = :blockerTaskId
              and blocked.archived = false
            """)
    List<UUID> findActiveDependentColumnIdsByBlockerTaskId(@Param("blockerTaskId") UUID blockerTaskId);

    @Modifying(clearAutomatically = false, flushAutomatically = true)
    @Query("delete from TaskLinkEntity link where link.blockerTaskId = :taskId or link.blockedTaskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying(clearAutomatically = false, flushAutomatically = true)
    @Query("delete from TaskLinkEntity link where link.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TaskLinkEntity link where link.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update TaskLinkEntity link set link.createdBy = :replacement where link.createdBy = :userId")
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);
}
