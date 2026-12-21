package io.devflow.auth.internal;

import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.JwtProperties;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.AuthMutationTransaction;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class BrowserSessionService {

    private static final Logger log = LoggerFactory.getLogger(BrowserSessionService.class);
    private static final int MAX_PAGE_SIZE = 50;

    private final RefreshTokenRepository refreshTokens;
    private final UserRepository users;
    private final JwtProperties jwtProperties;
    private final AuthMetrics metrics;
    private final Clock clock;
    private final TransactionOperations transactions;

    BrowserSessionService(RefreshTokenRepository refreshTokens, UserRepository users, JwtProperties jwtProperties,
                          AuthMetrics metrics, Clock clock, TransactionOperations transactions) {
        this.refreshTokens = refreshTokens;
        this.users = users;
        this.jwtProperties = jwtProperties;
        this.metrics = metrics;
        this.clock = clock;
        this.transactions = transactions;
    }

    @Transactional(readOnly = true)
    public SessionPage list(UserPrincipal principal, int limit, String cursor) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new AuthProblemException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Limit must be between 1 and 50.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        SessionCursor before = cursor == null ? new SessionCursor(now, new UUID(0, 0)) : SessionCursor.decode(cursor);
        var rows = refreshTokens.findActiveFamilies(principal.getId(), principal.getTokenVersion(),
                now, now.minus(jwtProperties.getRefreshReuseGrace()), cursor == null, before.issuedAt(), before.family(),
                PageRequest.of(0, limit + 1));
        var sessions = rows.stream().limit(limit)
                .map(row -> new SessionSummary(row.getFamilyId(), row.getStartedAt(), row.getLastIssuedAt(),
                        row.getDeviceLabel(), principal.getSessionId() == null ? null
                        : row.getFamilyId().equals(principal.getSessionId())))
                .toList();
        if (rows.size() <= limit) {
            return new SessionPage(sessions, null);
        }
        SessionSummary last = sessions.getLast();
        return new SessionPage(sessions, new SessionCursor(last.lastIssuedAt(), last.sessionId()).encode());
    }

    public void revoke(UserPrincipal principal, UUID target) {
        AuthMutationTransaction.execute(transactions, status -> {
            revokeFamily(principal, target);
            return null;
        });
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void revokeOthers(UserPrincipal principal) {
        AuthMutationTransaction.execute(transactions, status -> {
            requireLiveSession(principal.getId(), principal.getTokenVersion(), principal.getSessionId());
            return refreshTokens.revokeOthersForUser(principal.getId(), principal.getSessionId(), clock.instant());
        });
    }

    private void revokeFamily(UserPrincipal principal, UUID target) {
        UUID owner = principal.getId();
        UUID caller = principal.getSessionId();
        int version = requireLiveSession(owner, principal.getTokenVersion(), caller).getTokenVersion();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant graceStart = now.minus(jwtProperties.getRefreshReuseGrace());
        if ((!caller.equals(target) && !refreshTokens.isActiveFamily(owner, target, version, now, graceStart))
                || refreshTokens.revokeFamily(owner, target, now) == 0) {
            throw new AuthProblemException(HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "Session was not found.");
        }

        String mode = caller.equals(target) ? "self" : "remote";
        String correlationId = MDC.get("correlationId");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                log.info("Browser session revoked mode={} actorId={} familyId={} correlationId={}",
                        mode, owner, target, correlationId);
                metrics.sessionRevoked(mode);
            }
        });
    }

    /** Loads the owner under the account lock and denies sensitive writes from inactive families. */
    @Transactional(propagation = Propagation.MANDATORY)
    public UserEntity requireLiveSession(UUID owner, int version, UUID family) {
        UserEntity user = users.findByIdForUpdate(owner)
                .filter(UserEntity::isActive)
                .filter(found -> found.getTokenVersion() == version)
                .orElseThrow(BrowserSessionService::inactiveSession);
        if (family == null) {
            throw new AuthProblemException(HttpStatus.CONFLICT, "SESSION_REFRESH_REQUIRED",
                    "Refresh your sign-in before changing session settings.");
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!refreshTokens.isActiveFamily(owner, family, version, now, now.minus(jwtProperties.getRefreshReuseGrace()))) {
            throw inactiveSession();
        }
        return user;
    }

    private static AuthProblemException inactiveSession() {
        return new AuthProblemException(HttpStatus.UNAUTHORIZED, "SESSION_INACTIVE", "This sign-in is no longer active.");
    }

    public record SessionSummary(UUID sessionId, Instant startedAt, Instant lastIssuedAt, String deviceLabel,
                                 Boolean current) {}

    public record SessionPage(List<SessionSummary> sessions, String nextCursor) {}

    private record SessionCursor(Instant issuedAt, UUID family) {

        private static final int ENCODED_LENGTH = 39;
        private static final int VERSION = 1;
        private static final int BYTES = 1 + Long.BYTES + Integer.BYTES + 2 * Long.BYTES;
        private static final long MAX_EPOCH_SECOND = Instant.parse("9999-12-31T23:59:59Z").getEpochSecond();

        String encode() {
            byte[] bytes = ByteBuffer.allocate(BYTES).put((byte) VERSION)
                    .putLong(issuedAt.getEpochSecond()).putInt(issuedAt.getNano())
                    .putLong(family.getMostSignificantBits()).putLong(family.getLeastSignificantBits())
                    .array();
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }

        static SessionCursor decode(String encoded) {
            if (encoded.length() == ENCODED_LENGTH) {
                try {
                    ByteBuffer data = ByteBuffer.wrap(Base64.getUrlDecoder().decode(encoded));
                    int version = data.get();
                    long seconds = data.getLong();
                    int nanos = data.getInt();
                    UUID family = new UUID(data.getLong(), data.getLong());
                    if (version == VERSION && seconds >= 0 && seconds <= MAX_EPOCH_SECOND
                            && nanos >= 0 && nanos < 1_000_000_000) {
                        SessionCursor cursor = new SessionCursor(Instant.ofEpochSecond(seconds, nanos), family);
                        if (cursor.encode().equals(encoded)) {
                            return cursor;
                        }
                    }
                } catch (IllegalArgumentException invalid) {
                    // Invalid base64 uses the same error as other malformed cursors.
                }
            }
            throw new AuthProblemException(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Invalid session cursor.");
        }
    }
}
