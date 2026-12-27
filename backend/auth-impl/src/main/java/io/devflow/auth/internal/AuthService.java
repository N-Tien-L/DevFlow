package io.devflow.auth.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.AuthResponse;
import io.devflow.auth.api.LoginRequest;
import io.devflow.auth.api.LogoutRequest;
import io.devflow.auth.api.MfaRequiredResponse;
import io.devflow.auth.api.MfaVerifyRequest;
import io.devflow.auth.api.RefreshTokenRequest;
import io.devflow.auth.api.SignInResponse;
import io.devflow.auth.api.UpdateProfileRequest;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceMemberPageResponse;
import io.devflow.auth.api.WorkspaceMemberSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.RefreshTokenEntity;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.exception.AccountNotVerifiedException;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.InvalidFieldException;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.exception.RateLimitExceededException;
import io.devflow.auth.internal.exception.ResourceNotFoundException;
import io.devflow.auth.internal.mfa.MfaChallenges;
import io.devflow.auth.internal.mfa.MfaFactors;
import io.devflow.auth.internal.mfa.MfaSignInEnforcement;
import io.devflow.auth.internal.oauth.OAuthFlowService;
import io.devflow.auth.internal.oauth.OAuthGrantService;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.JwtProperties;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.AuthMutationTransaction;
import io.devflow.auth.internal.support.AuthProfileProperties;
import io.devflow.auth.internal.support.InputSanitizer;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.StringUtils;

/**
 * Auth module core service.
 * Manages user accounts, authentication tokens, workspace memberships,
 * and implements the inter-module {@link AuthApi} contract.
 */
@Service
@Transactional(readOnly = true)
public class AuthService implements AuthApi, MfaSignInEnforcement {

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
    private final MfaFactors factors;
    private final MfaChallenges challenges;
    private final AuthProfileProperties profileProperties;
    private final OAuthGrantService grants;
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
            TransactionOperations transactionOperations,
            MfaFactors factors,
            MfaChallenges challenges,
            OAuthGrantService grants, AuthProfileProperties profileProperties) {
        this.profileProperties = profileProperties;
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
        this.factors = factors;
        this.challenges = challenges;
        this.grants = grants;
    }

    /**
     * Authenticates user credentials via email and password, returning JWT access and refresh tokens.
     * The password is checked before the account status so that the verification state of an email
     * is only disclosed to someone who knows its password.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SignInResponse login(LoginRequest request, String userAgent) {
        String email = InputSanitizer.normalizeEmail(request.email());
        UserRepository.LoginSnapshot user = userRepository.findLoginSnapshotByEmail(email).orElse(null);
        String passwordHash = user == null ? null : user.passwordHash();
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

        String deviceLabel = BrowserDeviceLabel.fromUserAgent(userAgent);
        SignInResponse result = AuthMutationTransaction.execute(transactionOperations, status -> {
            UserEntity locked = userRepository.findByIdForUpdate(user.id())
                    .filter(UserEntity::isActive)
                    .filter(found -> found.getTokenVersion() == user.tokenVersion())
                    .filter(found -> Objects.equals(found.getPasswordHash(), passwordHash))
                    .orElseThrow(() -> new InvalidTokenException("Sign-in expired. Please sign in again."));
            return firstFactorComplete(locked, deviceLabel);
        });
        return recordPrimarySignIn(result);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SignInResponse exchangeGitHub(String code, String binding, String userAgent) {
        return exchange(code, binding, userAgent, false);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SignInResponse exchangeMobile(String code, String verifier, String userAgent) {
        return exchange(code, OAuthFlowService.challenge(verifier), userAgent, true);
    }

    private SignInResponse exchange(String code, String binding, String userAgent, boolean mobile) {
        UUID owner = grants.findHandoffOwner(code, binding, mobile).orElseThrow(this::invalidHandoff);
        String deviceLabel = BrowserDeviceLabel.fromUserAgent(userAgent);
        SignInResponse result = AuthMutationTransaction.execute(transactionOperations, status -> {
            UserEntity locked = userRepository.findByIdForUpdate(owner)
                    .filter(UserEntity::isActive)
                    .orElseThrow(this::invalidHandoff);
            if (!grants.consumeHandoff(code, binding, owner, mobile)) {
                throw invalidHandoff();
            }
            return firstFactorComplete(locked, deviceLabel);
        });
        return recordPrimarySignIn(result);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public AuthResponse verifyMfa(MfaVerifyRequest request, String userAgent) {
        String deviceLabel = BrowserDeviceLabel.fromUserAgent(userAgent);
        AuthResponse result;
        try {
            result = AuthMutationTransaction.execute(transactionOperations, status -> {
                UUID owner = challenges.owner(request.challenge()).orElseThrow(MfaChallenges::invalidChallenge);
                UserEntity locked = userRepository.findByIdForUpdate(owner)
                        .filter(UserEntity::isActive).orElseThrow(MfaChallenges::invalidChallenge);
                Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
                if (!challenges.verify(owner, locked.getTokenVersion(), request, now)) {
                    return null;
                }
                return newBrowserFamily(locked, deviceLabel, now);
            });
        } catch (RateLimitExceededException limited) {
            recordMfaSignIn("rate_limited");
            throw limited;
        } catch (AuthProblemException rejected) {
            recordMfaSignIn("MFA_CHALLENGE_INVALID".equals(rejected.getCode()) ? "challenge_invalid" : "unavailable");
            throw rejected;
        }

        if (result == null) {
            recordMfaSignIn("invalid_factor");
            throw MfaChallenges.invalidCode();
        }
        recordMfaSignIn("verified");
        return result;
    }

    @Override
    public boolean isEnforced() {
        return true;
    }

    private AuthProblemException invalidHandoff() {
        metrics.oauth("login", "handoff_invalid");
        return new AuthProblemException(HttpStatus.BAD_REQUEST, "OAUTH_HANDOFF_INVALID",
                "This sign-in link has expired or was already used. Please sign in again.");
    }

    private SignInResponse recordPrimarySignIn(SignInResponse result) {
        if (result instanceof MfaRequiredResponse) {
            recordMfaSignIn("challenge_issued");
        }
        return result;
    }

    private void recordMfaSignIn(String outcome) {
        metrics.mfaSignIn(outcome);
        log.info("MFA sign-in outcome={} correlationId={}", outcome, MDC.get("correlationId"));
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
        RefreshOutcome outcome = AuthMutationTransaction.execute(transactionOperations,
                status -> rotateRefreshToken(claims.userId(), claims.jti(), claims.version()));
        metrics.refresh(outcome.result());
        if (outcome.revokedFamily() != null) {
            log.warn("Refresh token reuse detected for user {} family {}; family revoked",
                    claims.userId(), outcome.revokedFamily());
        }
        if (outcome.response() == null) {
            throw new InvalidTokenException(outcome.detail());
        }
        return outcome.response();
    }

    private RefreshOutcome rotateRefreshToken(UUID userId, UUID jti, int tokenVersion) {
        // Every rotation and replay locks the same durable owner before reading token state.
        // Unlike a family root, this row cannot be purged while descendants are valid.
        UserEntity user = userRepository.findByIdForUpdate(userId).orElse(null);
        if (user == null || !user.isActive()) {
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }
        if (tokenVersion != user.getTokenVersion()) {
            return RefreshOutcome.rejected("Refresh token was revoked by a password change. Please sign in again.");
        }

        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        RefreshTokenEntity existing = refreshTokenRepository.findByIdAndUser_Id(jti, userId).orElse(null);
        if (existing == null || existing.getRevokedAt() != null || !existing.getExpiresAt().isAfter(now)
                || !existing.wasIssuedAtVersion(tokenVersion)) {
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }

        if (refreshTokenRepository.markUsed(jti, userId, now) == 1) {
            return RefreshOutcome.success(issueSuccessor(user, existing, now), "rotated");
        }

        // The row may already have been used or removed by expiry cleanup.
        RefreshTokenEntity fresh = refreshTokenRepository.findByIdAndUser_Id(jti, userId).orElse(null);
        if (fresh == null || fresh.getRevokedAt() != null || fresh.getUsedAt() == null) {
            return RefreshOutcome.rejected(INVALID_REFRESH_DETAIL);
        }

        Instant graceDeadline = fresh.getUsedAt().plus(jwtProperties.getRefreshReuseGrace());
        if (!now.isAfter(graceDeadline)) {
            return RefreshOutcome.success(issueSuccessor(user, fresh, now), "grace");
        }

        refreshTokenRepository.revokeFamily(userId, fresh.getFamilyId(), now);
        return RefreshOutcome.reuse(fresh.getFamilyId());
    }

    private record RefreshOutcome(AuthResponse response, String result, String detail, UUID revokedFamily) {
        static RefreshOutcome success(AuthResponse response, String result) {
            return new RefreshOutcome(response, result, null, null);
        }

        static RefreshOutcome rejected(String detail) {
            return new RefreshOutcome(null, "rejected", detail, null);
        }

        static RefreshOutcome reuse(UUID familyId) {
            return new RefreshOutcome(null, "reuse_detected", INVALID_REFRESH_DETAIL, familyId);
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

    /** Called only with the owner locked and current primary proof established. */
    private SignInResponse firstFactorComplete(UserEntity user, String deviceLabel) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (factors.enabled(user.getId())) {
            try {
                return challenges.issue(user.getId(), user.getTokenVersion(), now);
            } catch (AuthProblemException unavailable) {
                recordMfaSignIn("unavailable");
                throw unavailable;
            }
        }
        return newBrowserFamily(user, deviceLabel, now);
    }

    AuthResponse newBrowserFamily(UserEntity user, String deviceLabel, Instant now) {
        UUID family = UUID.randomUUID();
        return issueTokenPair(user, family, family, now, now, deviceLabel);
    }

    private AuthResponse issueSuccessor(UserEntity user, RefreshTokenEntity previous, Instant now) {
        return issueTokenPair(user, previous.getFamilyId(), UUID.randomUUID(), now,
                previous.getFamilyStartedAt(), previous.getDeviceLabel());
    }

    private AuthResponse issueTokenPair(UserEntity user, UUID familyId, UUID jti, Instant now, Instant startedAt,
                                        String deviceLabel) {
        // Limit issuance only. Replays beyond grace must still commit family revocation.
        if (!jti.equals(familyId)) {
            rateLimiter.checkRateLimit(RateLimitProperties.REFRESH_FAMILY, familyId.toString());
        }
        Instant refreshExpiresAt = now.plusMillis(jwtProperties.getRefreshTokenExpirationMs())
                .truncatedTo(ChronoUnit.SECONDS);
        UUID userId = user.getId();
        String email = user.getEmail();
        int tokenVersion = user.getTokenVersion();
        UserEntity ownerRef = userRepository.getReferenceById(userId);
        // Keep row metadata ordered across replicas without changing the token lifetime or replay clock.
        Instant createdAt = now.isBefore(startedAt) ? startedAt : now;
        refreshTokenRepository.save(new RefreshTokenEntity(jti, familyId, ownerRef, refreshExpiresAt, createdAt,
                tokenVersion, startedAt, deviceLabel));
        String accessToken = jwtTokenProvider.generateAccessToken(userId, email, tokenVersion, familyId);
        String refreshToken = jwtTokenProvider.generateRefreshToken(userId, email, tokenVersion, jti, now, refreshExpiresAt);
        long expiresIn = jwtProperties.getAccessTokenExpirationMs() / 1000;
        return AuthResponse.of(accessToken, refreshToken, expiresIn, toUserSummary(user));
    }

    private UserSummary toUserSummary(UserEntity user) {
        return new UserSummary(user.getId(), user.getEmail(), user.getFullName(), user.getAvatarUrl());
    }

    // Without this the class-level read-only transaction makes the row lock fail on PostgreSQL.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void logout(LogoutRequest request) {
        if (request == null || !StringUtils.hasText(request.refreshToken())) {
            return;
        }
        var claims = jwtTokenProvider.parseRefresh(request.refreshToken());
        if (claims == null) {
            return;
        }
        Instant now = clock.instant();
        transactionOperations.executeWithoutResult(status ->
                userRepository.findByIdForUpdate(claims.userId()).flatMap(user ->
                        refreshTokenRepository.findByIdAndUser_Id(claims.jti(), claims.userId())).ifPresent(existing -> {
                    UUID familyId = existing.getFamilyId();
                    refreshTokenRepository.revokeFamily(claims.userId(), familyId, now);
                }));
    }

    @Transactional
    public UserSummary updateProfile(UUID userId, UpdateProfileRequest request) {
        rateLimiter.checkRateLimit(RateLimitProperties.PROFILE_UPDATE, userId.toString());
        if (request == null || (request.fullName() == null && request.avatarUrl() == null)) {
            throw new AuthProblemException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                    "At least one profile field must be provided.");
        }
        UserEntity user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "User not found with id: " + userId));

        if (request.fullName() != null) {
            String sanitized = InputSanitizer.sanitizeDisplayName(request.fullName());
            if (sanitized.isEmpty() || sanitized.length() > 255) {
                throw new InvalidFieldException("fullName", "Full name must contain between 1 and 255 visible characters");
            }
            user.setFullName(sanitized);
        }
        if (request.avatarUrl() != null) {
            user.setAvatarUrl(validateAvatarUrl(request.avatarUrl()));
        }
        UserEntity saved = userRepository.saveAndFlush(user);
        return toUserSummary(saved);
    }

    private String validateAvatarUrl(String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        if (raw.isBlank() || raw.length() > 512) {
            throw new InvalidFieldException("avatarUrl", "Avatar URL must be a valid HTTPS URL up to 512 characters");
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c) || c <= 0x1F || c == 0x7F) {
                throw new InvalidFieldException("avatarUrl", "Avatar URL must not contain whitespace or control characters");
            }
        }
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException e) {
            throw new InvalidFieldException("avatarUrl", "Avatar URL must be a valid HTTPS URL");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || (uri.getRawAuthority() != null && uri.getRawAuthority().indexOf('@') >= 0)) {
            throw new InvalidFieldException("avatarUrl", "Avatar URL must be a valid HTTPS URL without userinfo or fragment");
        }
        if (!profileProperties.isAvatarHostAllowed(uri.getHost())) {
            throw new InvalidFieldException("avatarUrl", "Avatar URL host is not allowed");
        }
        return raw;
    }
}
