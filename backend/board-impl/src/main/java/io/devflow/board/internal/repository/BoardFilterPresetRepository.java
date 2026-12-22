package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardFilterPresetEntity;
import io.devflow.board.internal.entity.FilterPresetScope;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence operations for user-scoped and board-scoped saved filter presets. */
@Repository
public interface BoardFilterPresetRepository extends JpaRepository<BoardFilterPresetEntity, UUID> {

    @Query("""
            select preset from BoardFilterPresetEntity preset
            where preset.boardId = :boardId
              and (preset.scope = io.devflow.board.internal.entity.FilterPresetScope.BOARD
                   or (preset.scope = io.devflow.board.internal.entity.FilterPresetScope.USER
                       and preset.ownerUserId = :userId))
            order by preset.scope asc, lower(preset.name) asc, preset.id asc
            """)
    List<BoardFilterPresetEntity> findVisibleForUser(
            @Param("boardId") UUID boardId,
            @Param("userId") UUID userId);

    Optional<BoardFilterPresetEntity> findByIdAndBoardId(UUID id, UUID boardId);

    @Query("""
            select count(preset) > 0 from BoardFilterPresetEntity preset
            where preset.boardId = :boardId
              and preset.ownerUserId = :ownerUserId
              and preset.scope = io.devflow.board.internal.entity.FilterPresetScope.USER
              and lower(preset.name) = lower(:name)
            """)
    boolean existsUserPresetWithNameIgnoreCase(
            @Param("boardId") UUID boardId,
            @Param("ownerUserId") UUID ownerUserId,
            @Param("name") String name);

    @Query("""
            select count(preset) > 0 from BoardFilterPresetEntity preset
            where preset.boardId = :boardId
              and preset.scope = io.devflow.board.internal.entity.FilterPresetScope.BOARD
              and lower(preset.name) = lower(:name)
            """)
    boolean existsBoardPresetWithNameIgnoreCase(
            @Param("boardId") UUID boardId,
            @Param("name") String name);

    long countByBoardIdAndOwnerUserIdAndScope(UUID boardId, UUID ownerUserId, FilterPresetScope scope);

    long countByBoardIdAndScope(UUID boardId, FilterPresetScope scope);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            delete from BoardFilterPresetEntity preset
            where preset.ownerUserId = :userId
              and preset.scope = io.devflow.board.internal.entity.FilterPresetScope.USER
            """)
    int deletePersonalPresetsByOwner(@Param("userId") UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update BoardFilterPresetEntity preset
            set preset.ownerUserId = :replacement
            where preset.ownerUserId = :userId
              and preset.scope = io.devflow.board.internal.entity.FilterPresetScope.BOARD
            """)
    int anonymiseBoardPresetOwner(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardFilterPresetEntity preset where preset.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardFilterPresetEntity preset where preset.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
