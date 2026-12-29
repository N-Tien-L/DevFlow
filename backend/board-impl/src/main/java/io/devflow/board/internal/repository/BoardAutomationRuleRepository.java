package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.AutomationTriggerType;
import io.devflow.board.internal.entity.BoardAutomationRuleEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned automation rules (T-075). */
@Repository
public interface BoardAutomationRuleRepository extends JpaRepository<BoardAutomationRuleEntity, UUID> {

    List<BoardAutomationRuleEntity> findByBoardIdOrderByCreatedAtAscIdAsc(UUID boardId);

    List<BoardAutomationRuleEntity> findByBoardIdAndEnabledTrueAndTriggerTypeOrderByCreatedAtAscIdAsc(
            UUID boardId, AutomationTriggerType triggerType);

    Optional<BoardAutomationRuleEntity> findByIdAndBoardId(UUID id, UUID boardId);

    long countByBoardId(UUID boardId);

    @Query("""
            select rule from BoardAutomationRuleEntity rule
            where rule.triggerConfigJson like concat('%', :userIdText, '%')
               or rule.actionConfigJson like concat('%', :userIdText, '%')
            """)
    List<BoardAutomationRuleEntity> findReferencingUserId(@Param("userIdText") String userIdText);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BoardAutomationRuleEntity rule set rule.createdBy = :replacement where rule.createdBy = :userId")
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardAutomationRuleEntity rule where rule.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardAutomationRuleEntity rule where rule.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
