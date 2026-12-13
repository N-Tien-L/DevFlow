package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.SprintEntity;
import io.devflow.board.internal.entity.SprintStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for board sprints. */
@Repository
public interface SprintRepository extends JpaRepository<SprintEntity, UUID> {

    List<SprintEntity> findByBoardIdOrderByCreatedAtAscIdAsc(UUID boardId);

    Optional<SprintEntity> findByIdAndBoardId(UUID id, UUID boardId);

    boolean existsByBoardIdAndStatus(UUID boardId, SprintStatus status);

    long countByBoardId(UUID boardId);

    Optional<SprintEntity> findFirstByBoardIdAndStatusOrderByStartedAtDescIdDesc(UUID boardId, SprintStatus status);

    Optional<SprintEntity> findFirstByBoardIdAndStatusOrderByCompletedAtDescIdDesc(UUID boardId, SprintStatus status);

    Optional<SprintEntity> findFirstByBoardIdOrderByCreatedAtDescIdDesc(UUID boardId);

    @Query("select sprint.boardId from SprintEntity sprint where sprint.id = :sprintId")
    Optional<UUID> findBoardIdBySprintId(@Param("sprintId") UUID sprintId);

    /** GDPR user deletion cleanup: anonymizes sprint creator while preserving sprint history. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update SprintEntity sprint set sprint.createdBy = :replacement where sprint.createdBy = :userId")
    int anonymiseCreator(@Param("userId") UUID userId, @Param("replacement") UUID replacement);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from SprintEntity sprint where sprint.boardId = :boardId")
    int deleteByBoardId(@Param("boardId") UUID boardId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from SprintEntity sprint where sprint.boardId in :boardIds")
    int deleteByBoardIdIn(@Param("boardIds") Collection<UUID> boardIds);
}
