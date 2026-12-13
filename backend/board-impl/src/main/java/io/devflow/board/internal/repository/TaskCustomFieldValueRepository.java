package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskCustomFieldValueEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for task custom field values (T-076). */
@Repository
public interface TaskCustomFieldValueRepository extends JpaRepository<TaskCustomFieldValueEntity, UUID> {

    List<TaskCustomFieldValueEntity> findAllByTaskId(UUID taskId);

    List<TaskCustomFieldValueEntity> findAllByTaskIdIn(Collection<UUID> taskIds);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskCustomFieldValueEntity v where v.taskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskCustomFieldValueEntity v where v.fieldId = :fieldId")
    int deleteByFieldId(@Param("fieldId") UUID fieldId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskCustomFieldValueEntity v
            where v.fieldId in (select f.id from BoardCustomFieldEntity f where f.boardId = :boardId)
            """)
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from TaskCustomFieldValueEntity v
            where v.fieldId in (select f.id from BoardCustomFieldEntity f where f.boardId in :boardIds)
            """)
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
