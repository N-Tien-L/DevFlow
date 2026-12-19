package io.devflow.auth.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.AuthResponse;
import io.devflow.auth.api.LoginRequest;
import io.devflow.auth.api.RefreshTokenRequest;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.auth.api.WorkspaceMemberPageResponse;
import io.devflow.auth.api.WorkspaceMemberSummary;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.RefreshTokenEntity;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.exception.AccountNotVerifiedException;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.exception.ResourceNotFoundException;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.JwtProperties;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.InputSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Auth module core service.
 * Manages user accounts, authentication tokens, workspace memberships,
 * and implements the inter-module {@link AuthApi} contract.
 */
@Service
@Transactional(readOnly = true)
public class AuthService implements AuthApi {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final String INVALID_REFRESH_DETAIL = "Invalid or expired refresh token";

    private final UserRepository userRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final JwtProperties jwtProperties;
    private final AuthMetrics metrics;
    private final UserIdentityRepository identityRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final Clock clock;
    private final TransactionOperations transactionOperations;
    /**
     * A real BCrypt hash of a random value, matched against when an account has no password, so that the response
     * time does not reveal whether a password is set.
     */
    private final String dummyPasswordHash;
    private final RateLimiterService rateLimiter;

    public AuthService(
            UserRepository userRepository,
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository workspaceMemberRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider,
            JwtProperties jwtProperties,
            AuthMetrics metrics,
            UserIdentityRepository identityRepository,
            RefreshTokenRepository refreshTokenRepository,
            RateLimiterService rateLimiter,
            Clock clock,
            TransactionOperations transactionOperations) {
        this.userRepository = userRepository;
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.jwtProperties = jwtProperties;
        this.metrics = metrics;
        this.identityRepository = identityRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.clock = clock;
        this.rateLimiter = rateLimiter;
        this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
        this.transactionOperations = transactionOperations;
    }

    /**
     * Authenticates user credentials via email and password, returning JWT access and refresh tokens.
     * The password is checked before the account status so that the verification state of an email
     * is only disclosed to someone who knows its password.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AuthResponse login(LoginRequest request) {
        String email = InputSanitizer.normalizeEmail(request.email());
        UserEntity user = userRepository.findByEmail(email).orElse(null);
        String passwordHash = user == null ? null : user.getPasswordHash();
        if (passwordHash == null) {
            passwordEncoder.matches(request.password(), dummyPasswordHash);
            throw new BadCredentialsException("Invalid email or password");
        }
        if (!passwordEncoder.matches(request.password(), passwordHash)) {
            throw new BadCredentialsException("Invalid email or password");
        }

        if (!user.isActive()) {
            metrics.loginBlocked("unverified");
            throw new AccountNotVerifiedException();
        }

        return createAuthResponse(user);
    }

    /**
     * Rotates a single-use refresh token inside its token family.
     *
     * <p>Validation runs outside any database transaction. The rotation/revocation runs in one committed
     * transaction and failures are thrown afterwards so a detected-reuse revocation is never rolled back.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        var claims = jwtTokenProvider.parseRefresh(request.refreshToken());
        if (claims == null) {
            metrics.refresh("rejected");
            throw new InvalidTokenException(INVALID_REFRESH_DETAIL);
        }
        RefreshOutcome outcome = transactionOperations.execute(
                status -> rotateRefreshToken(claims.userId(), claims.jti(), claims.version()));
        if (outcome == null || outcome.response() == null) {
            String detail = outcome != null && outcome.detail() != null ? outcome.detail() : INVALID_REFRESH_DETAIL;
            throw new InvalidTokenException(detail);
        }
        return outcome.response();
    }

    private RefreshOutcome rotateRefreshToken(UUID userId, UUID jti, int tokenVersion) {
        // Every rotation and replay locks the same durable owner before reading token state.
        // Unlike a family root, this row cannot be purged while descendants are valid.
        UserEntity user = userRepository.findByIdForUpdate(userId).orElse(null);
        if (user == null) {
            metrics.refresh("rejected");
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }
        if (!user.isActive()) {
            metrics.refresh("rejected");
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }
        if (tokenVersion != user.getTokenVersion()) {
            metrics.refresh("rejected");
            return RefreshOutcome.rejected("Refresh token was revoked by a password change. Please sign in again.");
        }

        Instant now = clock.instant();
        RefreshTokenEntity existing = refreshTokenRepository.findByIdAndUser_Id(jti, userId).orElse(null);
        if (existing == null || existing.getRevokedAt() != null) {
            metrics.refresh("rejected");
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }

        UUID familyId = existing.getFamilyId();
        UserSummary summary = toUserSummary(user);
        int updated = refreshTokenRepository.markUsed(jti, userId, now);
        if (updated == 1) {
            AuthResponse response = issueTokenPair(user.getId(), user.getEmail(), user.getTokenVersion(),
                    summary, familyId, UUID.randomUUID(), now);
            metrics.refresh("rotated");
            return RefreshOutcome.success(response);
        }

        // Another request updated this row first; re-read committed state (markUsed clears the persistence context).
        RefreshTokenEntity fresh = refreshTokenRepository.findByIdAndUser_Id(jti, userId).orElse(null);
        if (fresh == null || fresh.getRevokedAt() != null || fresh.getUsedAt() == null) {
            metrics.refresh("rejected");
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }

        Instant graceDeadline = fresh.getUsedAt().plus(jwtProperties.getRefreshReuseGrace());
        if (!now.isAfter(graceDeadline)) {
            AuthResponse response = issueTokenPair(user.getId(), user.getEmail(), user.getTokenVersion(),
                    summary, fresh.getFamilyId(), UUID.randomUUID(), now);
            metrics.refresh("grace");
            return RefreshOutcome.success(response);
        }

        refreshTokenRepository.revokeFamily(fresh.getFamilyId(), now);
        metrics.refresh("reuse_detected");
        log.warn("Refresh token reuse detected for user {} family {}; family revoked", userId, fresh.getFamilyId());
        return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
    }

    private record RefreshOutcome(AuthResponse response, String detail) {
        static RefreshOutcome success(AuthResponse response) {
            return new RefreshOutcome(response, null);
        }

        static RefreshOutcome rejected(String detail) {
            return new RefreshOutcome(null, detail);
        }

    }

    /**
     * Retrieves user summary for the currently authenticated user.
     */
    public UserSummary getCurrentUser(UUID userId) {
        return userRepository.findById(userId)
                .map(this::toUserSummary)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found with id: " + userId));
    }

    /**
     * Retrieves all workspaces that the user is a member of, along with their roles.
     */
    public List<WorkspaceSummary> getUserWorkspaces(UUID userId) {
        List<WorkspaceMemberEntity> memberships = workspaceMemberRepository.findAllByUserId(userId);
        List<WorkspaceSummary> result = new ArrayList<>();

        for (WorkspaceMemberEntity membership : memberships) {
            WorkspaceEntity workspace = membership.getWorkspace();
            if (workspace != null) {
                result.add(new WorkspaceSummary(
                        workspace.getId(),
                        workspace.getName(),
                        workspace.getSlug(),
                        membership.getRole().name(),
                        workspace.getCreatedAt(),
                        workspace.getDefaultBoardId()
                ));
            }
        }
        return result;
    }

    public WorkspaceMemberPageResponse getWorkspaceMembers(UUID actorId, UUID workspaceId, String query,
            int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (query != null && query.codePointCount(0, query.length()) > 100))
            throw new io.devflow.auth.internal.exception.InvalidWorkspaceMemberQueryException();
        if (!workspaceMemberRepository.existsByWorkspaceIdAndUserId(workspaceId, actorId)) {
            throw new ResourceNotFoundException("WORKSPACE_NOT_FOUND", "Workspace not found.");
        }
        String normalizedQuery = StringUtils.hasText(query) ? query.trim() : "";
        Page<WorkspaceMemberEntity> result = workspaceMemberRepository
                .findAllByWorkspace_IdAndUser_FullNameContainingIgnoreCaseOrderByUser_FullNameAscUser_IdAsc(
                        workspaceId, normalizedQuery, PageRequest.of(page, size));
        return new WorkspaceMemberPageResponse(
                result.getContent().stream().map(member -> new WorkspaceMemberSummary(
                        member.getUser().getId(), member.getUser().getFullName(), member.getUser().getAvatarUrl(),
                        member.getRole().name()))
                        .toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    // --- Inter-Module Contract (AuthApi) ---

    @Override
    @Transactional(readOnly = true)
    public Optional<String> findVerifiedEmail(UUID userId) {
        return userRepository.findById(userId)
                .filter(user -> user.isActive() && user.getEmailVerifiedAt() != null)
                .map(user -> user.getEmail());
    }

    @Override
    public Optional<UserSummary> findUser(UUID userId) {
        return userRepository.findById(userId).map(this::toUserSummary);
    }

    @Override
    public Map<UUID, UserSummary> findUsers(Collection<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        Set<UUID> uniqueIds = new LinkedHashSet<>();
        for (UUID id : userIds) {
            if (id != null) {
                uniqueIds.add(id);
            }
        }
        if (uniqueIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, UserSummary> result = new LinkedHashMap<>();
        for (UserEntity user : userRepository.findAllById(uniqueIds)) {
            result.put(user.getId(), toUserSummary(user));
        }
        return Map.copyOf(result);
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        return workspaceMemberRepository.existsByWorkspaceIdAndUserId(workspaceId, userId);
    }

    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        return getUserWorkspaces(userId);
    }

    /**
     * Called by Git &amp; CI while publishing outbox rows outside any transaction: the short timeout keeps a stuck
     * lookup well inside the outbox lease, so the row is not reclaimed and published twice.
     */
    @Override
    @Transactional(readOnly = true, timeout = 3)
    public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
        if (githubUserId <= 0) {
            return Optional.empty();
        }
        return identityRepository.findUserIdByProviderAndProviderUserId(
                IdentityProvider.GITHUB, Long.toString(githubUserId));
    }

    // --- Helper Methods ---

    /**
     * Mints DevFlow access and refresh tokens for a user, starting a new refresh-token family.
     * Also used after GitHub sign-in (handoff exchange), so both paths return the same response shape.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    AuthResponse createAuthResponse(UserEntity user) {
        UUID familyId = UUID.randomUUID();
        UserSummary summary = toUserSummary(user);
        Instant now = clock.instant();
        return transactionOperations.execute(status ->
                issueTokenPair(user.getId(), user.getEmail(), user.getTokenVersion(), summary, familyId, familyId, now));
    }

    private AuthResponse issueTokenPair(UUID userId, String email, int tokenVersion, UserSummary summary,
                                        UUID familyId, UUID jti, Instant now) {
        // Limit issuance only. Replays beyond grace must still commit family revocation.
        if (!jti.equals(familyId)) {
            rateLimiter.checkRateLimit(RateLimitProperties.REFRESH_FAMILY, familyId.toString());
        }
        Instant refreshExpiresAt = now.plusMillis(jwtProperties.getRefreshTokenExpirationMs())
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        UserEntity ownerRef = userRepository.getReferenceById(userId);
        refreshTokenRepository.save(new RefreshTokenEntity(jti, familyId, ownerRef, refreshExpiresAt, now));
        String accessToken = jwtTokenProvider.generateAccessToken(userId, email, tokenVersion);
        String refreshToken = jwtTokenProvider.generateRefreshToken(userId, email, tokenVersion, jti, now, refreshExpiresAt);
        long expiresIn = jwtProperties.getAccessTokenExpirationMs() / 1000;
        return AuthResponse.of(accessToken, refreshToken, expiresIn, summary);
    }

    private UserSummary toUserSummary(UserEntity user) {
        return new UserSummary(user.getId(), user.getEmail(), user.getFullName(), user.getAvatarUrl());
    }
}
