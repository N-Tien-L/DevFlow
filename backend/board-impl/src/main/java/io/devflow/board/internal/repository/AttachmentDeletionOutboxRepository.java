package io.devflow.board.internal.repository;

import io.devflow.board.internal.entity.AttachmentDeletionOutboxEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/** Persistence operations for durable object-storage deletion outbox rows (T-067). */
@Repository
public interface AttachmentDeletionOutboxRepository extends JpaRepository<AttachmentDeletionOutboxEntity, UUID> {

    @Query("""
            select o.id
            from AttachmentDeletionOutboxEntity o
            where o.nextAttemptAt <= :now
            order by o.nextAttemptAt asc, o.createdAt asc
            """)
    List<UUID> findDueIds(@Param("now") Instant now, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select o from AttachmentDeletionOutboxEntity o where o.id = :id")
    Optional<AttachmentDeletionOutboxEntity> claim(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("delete from AttachmentDeletionOutboxEntity o where o.id = :id")
    int deleteByOutboxId(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("delete from AttachmentDeletionOutboxEntity o where o.id = :id and o.nextAttemptAt = :dueAt")
    int deleteUnclaimed(@Param("id") UUID id, @Param("dueAt") Instant dueAt);
}
