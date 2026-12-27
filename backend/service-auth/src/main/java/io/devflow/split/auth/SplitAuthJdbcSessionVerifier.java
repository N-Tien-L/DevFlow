package io.devflow.split.auth;

import io.devflow.auth.internal.pat.PersonalAccessTokenCodec;
import io.devflow.auth.internal.verification.VerificationTokenGenerator;
import io.devflow.split.contract.auth.SplitJwtClaims;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Live decisions use Auth's owned tables and the existing refresh rotation grace. */
public final class SplitAuthJdbcSessionVerifier implements SplitAuthState {
    private final JdbcTemplate jdbc;
    private final Duration refreshReuseGrace;
    private final Set<UUID> approvedPatUsers;
    private final PersonalAccessTokenCodec patCodec = new PersonalAccessTokenCodec(new VerificationTokenGenerator());

    /** PAT authentication is opt-in for approved MCP users. Browser sessions use the normal Auth account state. */
    public SplitAuthJdbcSessionVerifier(DataSource dataSource, Duration refreshReuseGrace, Set<UUID> approvedPatUsers) {
        this.jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource));
        this.jdbc.setQueryTimeout(2);
        this.refreshReuseGrace = Objects.requireNonNull(refreshReuseGrace);
        if (refreshReuseGrace.isNegative()) {
            throw new IllegalArgumentException("Refresh reuse grace must be non-negative");
        }
        this.approvedPatUsers = Set.copyOf(approvedPatUsers);
    }

    @Override
    public boolean isSessionLive(SplitJwtClaims claims, Instant now) {
        return exists("""
                SELECT EXISTS (
                    SELECT 1 FROM public.users u
                    JOIN public.refresh_tokens r ON r.user_id = u.id
                    WHERE u.id = ? AND u.status = 'ACTIVE' AND u.token_version = ?
                      AND r.family_id = ? AND COALESCE(r.session_token_version, 0) = u.token_version
                      AND r.revoked_at IS NULL AND r.expires_at > ?
                      AND (r.used_at IS NULL OR r.used_at >= ?)
                )
                """, claims.userId(), claims.tokenVersion(), claims.sessionId(), utc(now),
                utc(now.minus(refreshReuseGrace)));
    }

    @Override
    public Optional<PatOwner> verifyMcpPat(String token, Instant now) {
        return patCodec.publicPrefix(token).flatMap(prefix -> jdbc.query("""
                SELECT u.id, u.token_version, p.token_hash, p.expires_at
                FROM public.personal_access_tokens p
                JOIN public.users u ON u.id = p.user_id
                WHERE p.token_prefix = ? AND u.status = 'ACTIVE' AND p.revoked_at IS NULL
                  AND (p.expires_at IS NULL OR p.expires_at > ?)
                """, rows -> {
                    if (!rows.next()) {
                        return Optional.empty();
                    }
                    UUID userId = rows.getObject("id", UUID.class);
                    if (!approvedPatUsers.contains(userId) || !patCodec.matches(token, rows.getString("token_hash"))) {
                        return Optional.empty();
                    }
                    OffsetDateTime expiresAt = rows.getObject("expires_at", OffsetDateTime.class);
                    return Optional.of(new PatOwner(userId, rows.getInt("token_version"),
                            expiresAt == null ? null : expiresAt.toInstant()));
                }, prefix, utc(now)));
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        return exists("""
                SELECT EXISTS (
                    SELECT 1 FROM public.workspace_members WHERE user_id = ? AND workspace_id = ?
                )
                """, userId, workspaceId);
    }

    @Override
    public boolean isPreboundGitHubId(long githubUserId) {
        return githubUserId > 0 && exists("""
                SELECT EXISTS (
                    SELECT 1 FROM public.user_identities i
                    JOIN public.users u ON u.id = i.user_id
                    WHERE i.provider = 'GITHUB' AND i.provider_user_id = ? AND u.status = 'ACTIVE'
                )
                """, Long.toString(githubUserId));
    }

    @Override
    public void revokeSessionFamily(UUID userId, UUID sessionId, Instant now) {
        jdbc.update("""
                UPDATE public.refresh_tokens SET revoked_at = ?
                WHERE user_id = ? AND family_id = ? AND revoked_at IS NULL
                """, utc(now), userId, sessionId);
    }

    @Override
    public void revokeAllUserSessions(UUID userId, Instant now) {
        jdbc.update("""
                UPDATE public.refresh_tokens SET revoked_at = ?
                WHERE user_id = ? AND revoked_at IS NULL
                """, utc(now), userId);
    }

    private boolean exists(String sql, Object... parameters) {
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, parameters));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
