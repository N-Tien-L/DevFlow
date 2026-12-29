package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskAssigneeEntity;
import io.devflow.board.internal.entity.TaskAssigneeId;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for ordered task assignees. */
@Repository
public interface TaskAssigneeRepository extends JpaRepository<TaskAssigneeEntity, TaskAssigneeId> {

    @Query("""
            select new io.devflow.board.internal.repository.TaskAssigneeRow(
                assignee.id.taskId, assignee.id.userId)
            from TaskAssigneeEntity assignee
            where assignee.id.taskId in :taskIds
            order by assignee.id.taskId asc, assignee.position asc, assignee.assignedAt asc, assignee.id.userId asc
            """)
    List<TaskAssigneeRow> findAssigneeRowsByTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    @Query("""
            select assignee.id.userId
            from TaskAssigneeEntity assignee
            where assignee.id.taskId = :taskId
            order by assignee.position asc, assignee.assignedAt asc, assignee.id.userId asc
            """)
    List<UUID> findUserIdsByTaskId(@Param("taskId") UUID taskId);

    @Query("""
            select distinct assignee.id.taskId
            from TaskAssigneeEntity assignee
            where assignee.id.userId = :userId
            """)
    List<UUID> findTaskIdsByUserId(@Param("userId") UUID userId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskAssigneeEntity assignee where assignee.id.taskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TaskAssigneeEntity assignee where assignee.id.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
