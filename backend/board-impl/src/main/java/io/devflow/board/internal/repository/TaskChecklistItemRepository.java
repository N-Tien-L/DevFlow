package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskChecklistItemEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned ordered task checklist items. */
@Repository
public interface TaskChecklistItemRepository extends JpaRepository<TaskChecklistItemEntity, UUID> {

    List<TaskChecklistItemEntity> findByTaskIdOrderByPositionAscIdAsc(UUID taskId);

    @Query("""
            select new io.devflow.board.internal.repository.TaskChecklistProgressRow(
                item.taskId,
                sum(case when item.completed = true then 1L else 0L end),
                count(item))
            from TaskChecklistItemEntity item
            where item.taskId in :taskIds
            group by item.taskId
            """)
    List<TaskChecklistProgressRow> findProgressByTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskChecklistItemEntity item where item.taskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    /** Anonymizes a deleted user's checklist creator reference while preserving team checklist items (T-065). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update TaskChecklistItemEntity item
            set item.createdBy = :replacement
            where item.createdBy = :userId
            """)
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);
}
