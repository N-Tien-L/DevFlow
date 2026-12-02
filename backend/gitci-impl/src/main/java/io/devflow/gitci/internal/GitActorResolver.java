package io.devflow.gitci.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.common.event.EventTypes;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Maps the GitHub sender stored on a PR outbox row to the DevFlow member who performed the action (T-049, D8).
 * Runs when the row is published, outside any transaction, so an exception thrown by auth's own transactional read
 * can never mark the outbox transaction rollback-only. Every failure degrades to {@code null}; the sender id is never
 * logged and never leaves this class except as the resolved DevFlow user id.
 */
@Component
class GitActorResolver {
    private static final Logger log = LoggerFactory.getLogger(GitActorResolver.class);
    private final AuthApi auth;
    private final MeterRegistry metrics;

    /** Short-lived, per-batch memo keyed by (githubId, workspaceId); holds the decision, not the sender id's meaning. */
    static final class Cache {
        private record Key(long githubId, UUID workspaceId) { }
        private record Decision(UUID userId, String outcome) { }
        private final Map<Key, Decision> decisions = new java.util.HashMap<>();
    }

    GitActorResolver(AuthApi auth, MeterRegistry metrics) {
        this.auth = auth; this.metrics = metrics;
    }

    /** Resolves the DevFlow actor for a PR row, or null. Commit rows are never attributed and record no metric. */
    UUID resolve(String eventType, Long githubId, UUID workspaceId, Cache cache) {
        if (!EventTypes.GIT_PR_OPENED.equals(eventType) && !EventTypes.GIT_PR_MERGED.equals(eventType)) return null;
        if (githubId == null || githubId <= 0 || workspaceId == null) return count("bot", null);
        var key = new Cache.Key(githubId, workspaceId);
        var known = cache.decisions.get(key);
        if (known == null) {
            known = lookup(githubId, workspaceId);
            cache.decisions.put(key, known);
        }
        return count(known.outcome(), known.userId());
    }

    private Cache.Decision lookup(long githubId, UUID workspaceId) {
        try {
            Optional<UUID> user = auth.findUserIdByGitHubId(githubId);
            if (user.isEmpty()) return new Cache.Decision(null, "unlinked");
            return auth.isWorkspaceMember(user.get(), workspaceId)
                    ? new Cache.Decision(user.get(), "resolved") : new Cache.Decision(null, "not_member");
        } catch (RuntimeException ex) {
            log.warn("Git actor resolution failed; publishing without actor type={}", ex.getClass().getSimpleName());
            return new Cache.Decision(null, "error");
        }
    }

    private UUID count(String outcome, UUID user) {
        metrics.counter("devflow.gitci.actor_resolution", "outcome", outcome).increment();
        return user;
    }
}
