package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskStatusTransitionEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for append-only task status-category transition history. */
@Repository
public interface TaskStatusTransitionRepository extends JpaRepository<TaskStatusTransitionEntity, UUID> {

    List<TaskStatusTransitionEntity> findByTaskIdOrderByOccurredAtAscIdAsc(UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskStatusTransitionEntity t where t.taskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskStatusTransitionEntity t where t.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskStatusTransitionEntity t where t.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
