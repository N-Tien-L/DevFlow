package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardCustomFieldEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned custom field definitions (T-076). */
@Repository
public interface BoardCustomFieldRepository extends JpaRepository<BoardCustomFieldEntity, UUID> {

    List<BoardCustomFieldEntity> findAllByBoardIdOrderByPositionAscIdAsc(UUID boardId);

    Optional<BoardCustomFieldEntity> findByIdAndBoardId(UUID id, UUID boardId);

    long countByBoardId(UUID boardId);

    @Query("""
            select count(f) > 0
            from BoardCustomFieldEntity f
            where f.boardId = :boardId and lower(f.name) = lower(:name)
            """)
    boolean existsByBoardIdAndNameIgnoreCase(
            @Param("boardId") UUID boardId,
            @Param("name") String name);

    @Query("""
            select count(f) > 0
            from BoardCustomFieldEntity f
            where f.boardId = :boardId and lower(f.name) = lower(:name) and f.id <> :excludeId
            """)
    boolean existsByBoardIdAndNameIgnoreCaseAndIdNot(
            @Param("boardId") UUID boardId,
            @Param("name") String name,
            @Param("excludeId") UUID excludeId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BoardCustomFieldEntity f set f.createdBy = :replacement where f.createdBy = :userId")
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardCustomFieldEntity f where f.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from BoardCustomFieldEntity f where f.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
