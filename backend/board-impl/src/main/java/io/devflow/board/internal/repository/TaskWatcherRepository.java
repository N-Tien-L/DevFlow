package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.TaskWatcherEntity;
import io.devflow.board.internal.entity.TaskWatcherId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence queries for Board-owned task watcher subscriptions. */
@Repository
public interface TaskWatcherRepository extends JpaRepository<TaskWatcherEntity, TaskWatcherId> {

    @Query("""
            select watcher.id.userId
            from TaskWatcherEntity watcher
            where watcher.id.taskId = :taskId
            order by watcher.createdAt asc, watcher.id.userId asc
            """)
    List<UUID> findWatcherUserIdsByTaskId(@Param("taskId") UUID taskId);

    @Query("select count(watcher) from TaskWatcherEntity watcher where watcher.id.taskId = :taskId")
    long countByTaskId(@Param("taskId") UUID taskId);

    @Query("""
            select watcher from TaskWatcherEntity watcher
            where watcher.id.taskId = :taskId and watcher.id.userId = :userId
            """)
    Optional<TaskWatcherEntity> findByTaskIdAndUserId(
            @Param("taskId") UUID taskId, @Param("userId") UUID userId);

    @Modifying(flushAutomatically = true)
    @Query("delete from TaskWatcherEntity watcher where watcher.id.taskId = :taskId")
    int deleteByTaskId(@Param("taskId") UUID taskId);

    /** Deletes all watcher subscriptions for a GDPR-deleted user (T-065). */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from TaskWatcherEntity watcher where watcher.id.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);
}
