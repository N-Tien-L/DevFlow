package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskLabelMappingEntity;
import io.devflow.board.internal.entity.TaskLabelMappingId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned task-to-label assignments. */
@Repository
public interface TaskLabelMappingRepository extends JpaRepository<TaskLabelMappingEntity, TaskLabelMappingId> {

    @Query("""
            select new io.devflow.board.internal.repository.TaskLabelRow(
                mapping.id.taskId, label.id, label.name, label.color)
            from TaskLabelMappingEntity mapping, TaskLabelEntity label
            where label.id = mapping.id.labelId and mapping.id.taskId in :taskIds
            order by label.name asc, label.id asc
            """)
    List<TaskLabelRow> findLabelsByTaskIds(@Param("taskIds") Collection<UUID> taskIds);

    @Query("select count(mapping) from TaskLabelMappingEntity mapping where mapping.id.taskId = :taskId")
    long countByTaskId(@Param("taskId") UUID taskId);

    @Query("""
            select mapping from TaskLabelMappingEntity mapping
            where mapping.id.taskId = :taskId and mapping.id.labelId = :labelId
            """)
    Optional<TaskLabelMappingEntity> findByTaskIdAndLabelId(
            @Param("taskId") UUID taskId, @Param("labelId") UUID labelId);

    @Query("select count(mapping) from TaskLabelMappingEntity mapping where mapping.id.labelId = :labelId")
    long countByLabelId(@Param("labelId") UUID labelId);
}