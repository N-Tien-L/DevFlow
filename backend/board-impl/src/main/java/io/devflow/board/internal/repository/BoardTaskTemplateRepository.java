package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.BoardTaskTemplateEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned task templates (T-075). */
@Repository
public interface BoardTaskTemplateRepository extends JpaRepository<BoardTaskTemplateEntity, UUID> {

    List<BoardTaskTemplateEntity> findByBoardIdAndBuiltInKeyIsNullOrderByCreatedAtAscIdAsc(UUID boardId);

    Optional<BoardTaskTemplateEntity> findByIdAndBoardId(UUID id, UUID boardId);

    Optional<BoardTaskTemplateEntity> findByBoardIdAndBuiltInKey(UUID boardId, String builtInKey);

    long countByBoardIdAndBuiltInKeyIsNull(UUID boardId);

    @Query("""
            select count(t) > 0 from BoardTaskTemplateEntity t
            where t.boardId = :boardId and lower(trim(t.name)) = lower(trim(:name))
            """)
    boolean existsByBoardIdAndNameIgnoreCase(@Param("boardId") UUID boardId, @Param("name") String name);

    @Query("""
            select count(t) > 0 from BoardTaskTemplateEntity t
            where t.boardId = :boardId and lower(trim(t.name)) = lower(trim(:name)) and t.id <> :excludeId
            """)
    boolean existsByBoardIdAndNameIgnoreCaseAndIdNot(
            @Param("boardId") UUID boardId, @Param("name") String name, @Param("excludeId") UUID excludeId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update BoardTaskTemplateEntity t set t.createdBy = :replacement where t.createdBy = :userId")
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardTaskTemplateEntity t where t.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(flushAutomatically = true)
    @Query("delete from BoardTaskTemplateEntity t where t.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
