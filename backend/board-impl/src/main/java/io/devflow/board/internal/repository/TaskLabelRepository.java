package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskLabelEntity;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/** Persistence queries for the Board-owned label catalog in {@code task_tags}. */
@Repository
public interface TaskLabelRepository extends JpaRepository<TaskLabelEntity, UUID> {

    List<TaskLabelEntity> findByBoardIdOrderByNameAscIdAsc(UUID boardId);

    Optional<TaskLabelEntity> findByIdAndBoardId(UUID id, UUID boardId);

    long countByBoardId(UUID boardId);

    Optional<TaskLabelEntity> findByBoardIdAndNameIgnoreCase(UUID boardId, String name);
}