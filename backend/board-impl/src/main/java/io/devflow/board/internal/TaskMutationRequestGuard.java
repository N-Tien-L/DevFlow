package io.devflow.board.internal;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Applies the shared per-actor quota before task writes.
 *
 * <p>Task mutations are authenticated (JWT) and authorized by workspace membership in the service layer,
 * so they do not require a Turnstile challenge; bot protection belongs on public auth forms.
 */
@Component
public class TaskMutationRequestGuard {

    private final AuthenticatedActorProvider actorProvider;

    private final BoardRateLimiter rateLimiter;
    private final BoardRateLimiter archiveReads;

    public TaskMutationRequestGuard(AuthenticatedActorProvider actorProvider, BoardRateLimiter rateLimiter,
            @Value("${devflow.board.archive.rate-limit.capacity:120}") long archiveCapacity,
            @Value("${devflow.board.archive.rate-limit.refill-seconds:60}") long archiveRefillSeconds) {
        this.actorProvider = actorProvider;
        this.rateLimiter = rateLimiter;
        this.archiveReads = new BoardRateLimiter(archiveCapacity, archiveRefillSeconds);
    }

    public void authorizeArchiveRead() {
        archiveReads.check(actorProvider.requireUserId());
    }

    /** Call once from each authenticated create/update/delete/move request, before opening a DB transaction. */
    public void authorizeMutation() {
        UUID actorId = actorProvider.requireUserId();
        rateLimiter.check(actorId);
    }
}
