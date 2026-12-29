package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardAutomationExecutionEntity;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned automation execution history (T-075). */
@Repository
public interface BoardAutomationExecutionRepository extends JpaRepository<BoardAutomationExecutionEntity, UUID> {

    List<BoardAutomationExecutionEntity> findByBoardIdOrderByExecutedAtDescIdDesc(UUID boardId, Pageable pageable);

    @Modifying(flushAutomatically = true)
    @Query("update BoardAutomationExecutionEntity e set e.ruleId = null where e.ruleId = :ruleId")
    int clearRuleReference(@Param("ruleId") UUID ruleId);

    @Modifying(flushAutomatically = true)
    @Query("update BoardAutomationExecutionEntity e set e.triggerTaskId = null where e.triggerTaskId = :taskId")
    int clearTaskReference(@Param("taskId") UUID taskId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardAutomationExecutionEntity e where e.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardAutomationExecutionEntity e where e.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
