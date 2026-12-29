package io.devflow.auth.internal;

import io.devflow.auth.api.AuthResponse;
import io.devflow.auth.api.LoginRequest;
import io.devflow.auth.api.RefreshTokenRequest;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.exception.AccountNotVerifiedException;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.exception.ResourceNotFoundException;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.RefreshTokenEntity;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.JwtProperties;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.auth.internal.support.AuthMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService Unit Tests")
class AuthServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private WorkspaceRepository workspaceRepository;

    @Mock
    private WorkspaceMemberRepository workspaceMemberRepository;

    @Mock
    private PasswordEncoder passwordEncoder;

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private JwtProperties jwtProperties;

    @Mock
    private AuthMetrics metrics;

    @Mock
    private UserIdentityRepository identityRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    private static final Instant NOW = Instant.parse("2026-12-19T02:00:00Z");

    @Mock private io.devflow.auth.internal.mfa.MfaFactors factors;
    @Mock private io.devflow.auth.internal.mfa.MfaChallenges challenges;
    @Mock private io.devflow.auth.internal.oauth.OAuthGrantService grants;
    private AuthService authService;

    private final UUID userId = UUID.randomUUID();
    private final String email = "developer@devflow.io";
    private final String rawPassword = "SecurePassword123!";
    private final String hashedPassword = "$2a$10$hashedpassword";
    private final String fullName = "Dev Flow";

    @BeforeEach
    void setUp() {
        when(passwordEncoder.encode(anyString())).thenReturn("$2a$10$dummy");
        authService = new AuthService(
                userRepository,
                workspaceRepository,
                workspaceMemberRepository,
                passwordEncoder,
                jwtTokenProvider,
                jwtProperties,
                metrics,
                identityRepository,
                refreshTokenRepository,
                mock(io.devflow.auth.internal.security.RateLimiterService.class),
                Clock.fixed(NOW, ZoneOffset.UTC),
                TransactionOperations.withoutTransaction(),
                factors,
                challenges,
                grants,
                new io.devflow.auth.internal.support.AuthProfileProperties());
    }

    @Test
    void mobileExchangeRequiresMfaBeforeIssuingAnyTokens() {
        String verifier = "a".repeat(43);
        String binding = io.devflow.auth.internal.oauth.OAuthFlowService.challenge(verifier);
        var challenge = io.devflow.auth.api.MfaRequiredResponse.of("challenge", NOW.plusSeconds(60));
        when(grants.findHandoffOwner("code", binding, true)).thenReturn(Optional.of(userId));
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(createActiveTestUser()));
        when(grants.consumeHandoff("code", binding, userId, true)).thenReturn(true);
        when(factors.enabled(userId)).thenReturn(true);
        when(challenges.issue(userId, 0, NOW)).thenReturn(challenge);

        assertThat(authService.exchangeMobile("code", verifier, null)).isSameAs(challenge);
        verifyNoInteractions(jwtTokenProvider, refreshTokenRepository);
    }

    private static UserRepository.LoginSnapshot snapshot(UserEntity user) {
        return new UserRepository.LoginSnapshot(user.getId(), user.getPasswordHash(), user.getStatus(),
                user.getTokenVersion());
    }

    /** New accounts start as PENDING_VERIFICATION. */
    private UserEntity createTestUser() {
        UserEntity user = new UserEntity(email, hashedPassword, fullName);
        ReflectionTestUtils.setField(user, "id", userId);
        return user;
    }

    private UserEntity createActiveTestUser() {
        UserEntity user = createTestUser();
        user.activate(Instant.now());
        return user;
    }

    @Nested
    @DisplayName("login()")
    class LoginTests {

        @Test
        @DisplayName("Should authenticate and return AuthResponse on valid credentials")
        void login_success() {
            LoginRequest request = new LoginRequest(email, rawPassword);
            UserEntity user = createActiveTestUser();

            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.of(snapshot(user)));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(userRepository.getReferenceById(userId)).thenReturn(user);
            when(passwordEncoder.matches(rawPassword, hashedPassword)).thenReturn(true);
            when(jwtProperties.getAccessTokenExpirationMs()).thenReturn(3600000L);
            when(jwtProperties.getRefreshTokenExpirationMs()).thenReturn(604800000L);
            when(jwtTokenProvider.generateAccessToken(eq(userId), eq(email), eq(0), any(UUID.class)))
                    .thenReturn("access-token-123");
            when(jwtTokenProvider.generateRefreshToken(eq(userId), eq(email), eq(0), any(UUID.class), eq(NOW), eq(NOW.plus(Duration.ofDays(7)))))
                    .thenReturn("refresh-token-123");

            AuthResponse response = (AuthResponse) authService.login(request, null);

            assertThat(response).isNotNull();
            assertThat(response.accessToken()).isEqualTo("access-token-123");
            assertThat(response.refreshToken()).isEqualTo("refresh-token-123");
            assertThat(response.user().id()).isEqualTo(userId);
            verify(refreshTokenRepository).save(any(RefreshTokenEntity.class));
        }

        @Test
        @DisplayName("Should throw BadCredentialsException when email not found")
        void login_userNotFound_throwsException() {
            LoginRequest request = new LoginRequest(email, rawPassword);
            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(BadCredentialsException.class)
                    .hasMessage("Invalid email or password");
        }

        @Test
        @DisplayName("Should throw BadCredentialsException when password does not match")
        void login_wrongPassword_throwsException() {
            LoginRequest request = new LoginRequest(email, "WrongPassword");
            UserEntity user = createTestUser();

            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.of(snapshot(user)));
            when(passwordEncoder.matches("WrongPassword", hashedPassword)).thenReturn(false);

            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(BadCredentialsException.class)
                    .hasMessage("Invalid email or password");
        }

        @Test
        @DisplayName("Should throw AccountNotVerifiedException when password matches but email is unverified")
        void login_unverifiedAccount_throwsAccountNotVerified() {
            LoginRequest request = new LoginRequest(email, rawPassword);
            UserEntity user = createTestUser();

            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.of(snapshot(user)));
            when(passwordEncoder.matches(rawPassword, hashedPassword)).thenReturn(true);

            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(AccountNotVerifiedException.class);
            verify(metrics).loginBlocked("unverified");
            verifyNoInteractions(jwtTokenProvider);
        }

        @Test
        @DisplayName("Password login on a GitHub-only account is the generic error, after a dummy BCrypt match")
        void login_passwordlessAccount_throwsBadCredentialsAfterDummyMatch() {
            LoginRequest request = new LoginRequest(email, rawPassword);
            UserEntity user = new UserEntity(email, null, fullName);
            user.activate(Instant.now());

            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.of(snapshot(user)));


            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(BadCredentialsException.class)
                    .hasMessage("Invalid email or password");
            // Same BCrypt cost as a real check, so timing does not reveal that the account has no password.
            verify(passwordEncoder).matches(rawPassword, "$2a$10$dummy");
            verify(passwordEncoder, never()).matches(any(), isNull());
            verifyNoInteractions(jwtTokenProvider);
        }

        @Test
        @DisplayName("Should not reveal verification state when password is wrong for an unverified account")
        void login_unverifiedAccountWrongPassword_throwsBadCredentials() {
            LoginRequest request = new LoginRequest(email, "WrongPassword");
            UserEntity user = createTestUser();

            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.of(snapshot(user)));
            when(passwordEncoder.matches("WrongPassword", hashedPassword)).thenReturn(false);

            assertThatThrownBy(() -> authService.login(request, null))
                    .isInstanceOf(BadCredentialsException.class);
        }

        @Test
        @DisplayName("Should normalise email case and whitespace before lookup")
        void login_normalisesEmail() {
            LoginRequest request = new LoginRequest("  Developer@DevFlow.IO ", rawPassword);
            when(userRepository.findLoginSnapshotByEmail(email)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.login(request, null)).isInstanceOf(BadCredentialsException.class);
            verify(userRepository).findLoginSnapshotByEmail(email);
            verify(passwordEncoder).matches(eq(rawPassword), anyString());
        }
    }

    @Nested
    @DisplayName("refreshToken()")
    class RefreshTokenTests {

        @Test
        @DisplayName("Should rotate refresh token inside its family when token is unused and valid")
        void refreshToken_success() {
            String refreshToken = "valid-refresh-token";
            UUID jti = UUID.randomUUID();
            UUID familyId = UUID.randomUUID();
            RefreshTokenRequest request = new RefreshTokenRequest(refreshToken);
            UserEntity user = createActiveTestUser();
            RefreshTokenEntity stored = new RefreshTokenEntity(jti, familyId, user, NOW.plus(Duration.ofDays(7)), NOW);

            when(jwtTokenProvider.parseRefresh(refreshToken)).thenReturn(new JwtTokenProvider.RefreshClaims(userId, jti, 0));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(userRepository.getReferenceById(userId)).thenReturn(user);
            when(refreshTokenRepository.findByIdAndUser_Id(jti, userId)).thenReturn(Optional.of(stored));
            when(refreshTokenRepository.markUsed(jti, userId, NOW)).thenReturn(1);
            when(jwtProperties.getAccessTokenExpirationMs()).thenReturn(3600000L);
            when(jwtProperties.getRefreshTokenExpirationMs()).thenReturn(604800000L);
            when(jwtTokenProvider.generateAccessToken(userId, email, 0, familyId)).thenReturn("new-access-token");
            when(jwtTokenProvider.generateRefreshToken(eq(userId), eq(email), eq(0), any(UUID.class), eq(NOW), eq(NOW.plus(Duration.ofDays(7)))))
                    .thenReturn("new-refresh-token");

            AuthResponse response = authService.refreshToken(request);

            assertThat(response).isNotNull();
            assertThat(response.accessToken()).isEqualTo("new-access-token");
            assertThat(response.refreshToken()).isEqualTo("new-refresh-token");
            verify(refreshTokenRepository).save(argThat(entity -> entity.getFamilyId().equals(familyId)
                    && !entity.getId().equals(jti)));
            verify(metrics).refresh("rotated");
        }

        @Test
        @DisplayName("Should throw InvalidTokenException when token signature is invalid or expired")
        void refreshToken_invalidSignature_throwsException() {
            RefreshTokenRequest request = new RefreshTokenRequest("corrupted-token");
            when(jwtTokenProvider.parseRefresh("corrupted-token")).thenReturn(null);

            assertThatThrownBy(() -> authService.refreshToken(request))
                    .isInstanceOf(InvalidTokenException.class)
                    .hasMessage("Invalid or expired refresh token");
            verify(metrics).refresh("rejected");
        }

        @Test
        @DisplayName("Should throw coarse InvalidTokenException when token type is access instead of refresh")
        void refreshToken_wrongTokenType_throwsException() {
            String token = "access-token-used-as-refresh";
            RefreshTokenRequest request = new RefreshTokenRequest(token);

            when(jwtTokenProvider.parseRefresh(token)).thenReturn(null);

            assertThatThrownBy(() -> authService.refreshToken(request))
                    .isInstanceOf(InvalidTokenException.class)
                    .hasMessage("Invalid or expired refresh token");
            verify(metrics).refresh("rejected");
        }

        @Test
        @DisplayName("Should reject a pre-rotation refresh token that has no jti")
        void refreshToken_missingJti_throwsException() {
            String token = "legacy-refresh-token";
            RefreshTokenRequest request = new RefreshTokenRequest(token);

            when(jwtTokenProvider.parseRefresh(token)).thenReturn(null);

            assertThatThrownBy(() -> authService.refreshToken(request))
                    .isInstanceOf(InvalidTokenException.class)
                    .hasMessage("Invalid or expired refresh token");
            verify(metrics).refresh("rejected");
            verifyNoInteractions(refreshTokenRepository);
        }

        @Test
        @DisplayName("Should refuse to refresh tokens for an account that is not active")
        void refreshToken_unverifiedAccount_throwsInvalidToken() {
            String token = "valid-refresh-token";
            UUID jti = UUID.randomUUID();
            RefreshTokenRequest request = new RefreshTokenRequest(token);

            when(jwtTokenProvider.parseRefresh(token)).thenReturn(new JwtTokenProvider.RefreshClaims(userId, jti, 0));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(createTestUser()));

            assertThatThrownBy(() -> authService.refreshToken(request))
                    .isInstanceOf(InvalidTokenException.class).hasMessage("Invalid or expired refresh token");
        }

        @Test
        @DisplayName("Should reject a refresh token minted before a password change, even within the same second")
        void refreshToken_staleTokenVersion_throwsInvalidToken() {
            String token = "refresh-token-before-reset";
            UUID jti = UUID.randomUUID();
            RefreshTokenRequest request = new RefreshTokenRequest(token);
            UserEntity user = createActiveTestUser();
            // Same instant as the token's issue time: only the version tells the two apart.
            user.changePassword("$2a$10$newhash", Instant.now());

            when(jwtTokenProvider.parseRefresh(token)).thenReturn(new JwtTokenProvider.RefreshClaims(userId, jti, 0));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> authService.refreshToken(request))
                    .isInstanceOf(InvalidTokenException.class)
                    .hasMessageContaining("revoked");
            verify(jwtTokenProvider, never()).generateRefreshToken(any(), any(), anyInt(), any(), any(), any());
        }

        @Test
        @DisplayName("Should revoke the family when a used token is replayed after the grace window")
        void refreshToken_reuseAfterGrace_revokesFamily() {
            String token = "replayed-refresh-token";
            UUID jti = UUID.randomUUID();
            UUID familyId = UUID.randomUUID();
            UserEntity user = createActiveTestUser();
            RefreshTokenEntity used = new RefreshTokenEntity(jti, familyId, user, NOW.plus(Duration.ofDays(7)), NOW);
            ReflectionTestUtils.setField(used, "usedAt", NOW.minusSeconds(31));

            when(jwtTokenProvider.parseRefresh(token)).thenReturn(new JwtTokenProvider.RefreshClaims(userId, jti, 0));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(refreshTokenRepository.findByIdAndUser_Id(jti, userId)).thenReturn(Optional.of(used));
            when(refreshTokenRepository.markUsed(jti, userId, NOW)).thenReturn(0);
            when(jwtProperties.getRefreshReuseGrace()).thenReturn(Duration.ofSeconds(30));

            assertThatThrownBy(() -> authService.refreshToken(new RefreshTokenRequest(token)))
                    .isInstanceOf(InvalidTokenException.class)
                    .hasMessage("Invalid or expired refresh token");
            verify(refreshTokenRepository).revokeFamily(userId, familyId, NOW);
            verify(metrics).refresh("reuse_detected");
        }

        @Test
        @DisplayName("Should issue a sibling pair exactly at the inclusive grace deadline")
        void refreshToken_retryWithinGrace_returnsSiblingPair() {
            String token = "retried-refresh-token";
            UUID jti = UUID.randomUUID();
            UUID familyId = UUID.randomUUID();
            UserEntity user = createActiveTestUser();
            RefreshTokenEntity used = new RefreshTokenEntity(jti, familyId, user, NOW.plus(Duration.ofDays(7)), NOW);
            ReflectionTestUtils.setField(used, "usedAt", NOW.minusSeconds(30));

            when(jwtTokenProvider.parseRefresh(token)).thenReturn(new JwtTokenProvider.RefreshClaims(userId, jti, 0));
            when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
            when(userRepository.getReferenceById(userId)).thenReturn(user);
            when(refreshTokenRepository.findByIdAndUser_Id(jti, userId)).thenReturn(Optional.of(used));
            when(refreshTokenRepository.markUsed(jti, userId, NOW)).thenReturn(0);
            when(jwtProperties.getRefreshReuseGrace()).thenReturn(Duration.ofSeconds(30));
            when(jwtProperties.getAccessTokenExpirationMs()).thenReturn(3600000L);
            when(jwtProperties.getRefreshTokenExpirationMs()).thenReturn(604800000L);
            when(jwtTokenProvider.generateAccessToken(userId, email, 0, familyId)).thenReturn("grace-access");
            when(jwtTokenProvider.generateRefreshToken(eq(userId), eq(email), eq(0), any(UUID.class), eq(NOW), eq(NOW.plus(Duration.ofDays(7)))))
                    .thenReturn("grace-refresh");

            AuthResponse response = authService.refreshToken(new RefreshTokenRequest(token));

            assertThat(response.accessToken()).isEqualTo("grace-access");
            assertThat(response.refreshToken()).isEqualTo("grace-refresh");
            verify(refreshTokenRepository, never()).revokeFamily(any(), any(), any());
            verify(metrics).refresh("grace");
        }
    }

    @Nested
    @DisplayName("getCurrentUser() & getUserWorkspaces()")
    class UserAndWorkspaceTests {

        @Test
        @DisplayName("Should return UserSummary when user exists")
        void getCurrentUser_success() {
            UserEntity user = createTestUser();
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            UserSummary summary = authService.getCurrentUser(userId);

            assertThat(summary).isNotNull();
            assertThat(summary.id()).isEqualTo(userId);
            assertThat(summary.email()).isEqualTo(email);
            assertThat(summary.fullName()).isEqualTo(fullName);
        }

        @Test
        @DisplayName("Should throw ResourceNotFoundException when user does not exist")
        void getCurrentUser_notFound_throwsException() {
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.getCurrentUser(userId))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasMessageContaining(userId.toString());
        }

        @Test
        @DisplayName("Should return list of WorkspaceSummary for current user")
        void getUserWorkspaces_success() {
            UserEntity user = createTestUser();
            WorkspaceEntity workspace = new WorkspaceEntity("Engineering", "engineering", user);
            UUID workspaceId = UUID.randomUUID();
            ReflectionTestUtils.setField(workspace, "id", workspaceId);

            WorkspaceMemberEntity member = new WorkspaceMemberEntity(workspace, user, WorkspaceRole.OWNER);

            when(workspaceMemberRepository.findAllByUserId(userId)).thenReturn(List.of(member));

            List<WorkspaceSummary> workspaces = authService.getUserWorkspaces(userId);

            assertThat(workspaces).hasSize(1);
            assertThat(workspaces.get(0).id()).isEqualTo(workspaceId);
            assertThat(workspaces.get(0).name()).isEqualTo("Engineering");
            assertThat(workspaces.get(0).slug()).isEqualTo("engineering");
            assertThat(workspaces.get(0).role()).isEqualTo("OWNER");
        }
    }

    @Nested
    @DisplayName("AuthApi Contract Implementation")
    class AuthApiContractTests {

        @Test
        @DisplayName("findUserIdByGitHubId returns the user who linked that GitHub account")
        void findUserIdByGitHubId_linked() {
            when(identityRepository.findUserIdByProviderAndProviderUserId(IdentityProvider.GITHUB, "4242"))
                    .thenReturn(Optional.of(userId));

            assertThat(authService.findUserIdByGitHubId(4242L)).contains(userId);
        }

        @Test
        @DisplayName("findUserIdByGitHubId is empty for an unknown GitHub account")
        void findUserIdByGitHubId_unknown() {
            when(identityRepository.findUserIdByProviderAndProviderUserId(IdentityProvider.GITHUB, "7"))
                    .thenReturn(Optional.empty());

            assertThat(authService.findUserIdByGitHubId(7L)).isEmpty();
        }

        @Test
        @DisplayName("findUserIdByGitHubId never queries for a non-positive id")
        void findUserIdByGitHubId_nonPositive() {
            assertThat(authService.findUserIdByGitHubId(0L)).isEmpty();
            assertThat(authService.findUserIdByGitHubId(-5L)).isEmpty();
            verifyNoInteractions(identityRepository);
        }

        @Test
        @DisplayName("findWorkspacesForUser lists only the caller's memberships, with id and name")
        void findWorkspacesForUser_onlyCallersMemberships() {
            UserEntity user = createTestUser();
            WorkspaceEntity engineering = workspace("Engineering", user);
            WorkspaceEntity design = workspace("Design", user);
            when(workspaceMemberRepository.findAllByUserId(userId)).thenReturn(List.of(
                    new WorkspaceMemberEntity(engineering, user, WorkspaceRole.OWNER),
                    new WorkspaceMemberEntity(design, user, WorkspaceRole.MEMBER)));

            List<WorkspaceSummary> workspaces = authService.findWorkspacesForUser(userId);

            assertThat(workspaces).extracting(WorkspaceSummary::id)
                    .containsExactly(engineering.getId(), design.getId());
            assertThat(workspaces).extracting(WorkspaceSummary::name).containsExactly("Engineering", "Design");
            verify(workspaceMemberRepository).findAllByUserId(userId);
        }

        @Test
        @DisplayName("findWorkspacesForUser excludes a membership whose workspace was deleted")
        void findWorkspacesForUser_excludesDeletedWorkspace() {
            UserEntity user = createTestUser();
            WorkspaceEntity live = workspace("Live", user);
            WorkspaceMemberEntity orphan = new WorkspaceMemberEntity(workspace("Gone", user), user,
                    WorkspaceRole.MEMBER);
            ReflectionTestUtils.setField(orphan, "workspace", null);
            when(workspaceMemberRepository.findAllByUserId(userId)).thenReturn(List.of(
                    new WorkspaceMemberEntity(live, user, WorkspaceRole.MEMBER), orphan));

            assertThat(authService.findWorkspacesForUser(userId)).extracting(WorkspaceSummary::id)
                    .containsExactly(live.getId());
        }

        @Test
        @DisplayName("findWorkspacesForUser returns an empty list for a user without memberships")
        void findWorkspacesForUser_none() {
            when(workspaceMemberRepository.findAllByUserId(userId)).thenReturn(List.of());

            assertThat(authService.findWorkspacesForUser(userId)).isEmpty();
        }

        private WorkspaceEntity workspace(String name, UserEntity owner) {
            WorkspaceEntity workspace = new WorkspaceEntity(name, name.toLowerCase(), owner);
            ReflectionTestUtils.setField(workspace, "id", UUID.randomUUID());
            return workspace;
        }

        @Test
        @DisplayName("findUser should return UserSummary when user found")
        void findUser_found() {
            UserEntity user = createTestUser();
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            Optional<UserSummary> result = authService.findUser(userId);

            assertThat(result).isPresent();
            assertThat(result.get().email()).isEqualTo(email);
        }

        @Test
        @DisplayName("findUser should return empty when user not found")
        void findUser_notFound() {
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            Optional<UserSummary> result = authService.findUser(userId);

            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("findUsers batches repository lookup in a single query and skips nulls/duplicates")
        void findUsers_batchesInSingleQuery() {
            UUID otherId = UUID.randomUUID();
            UUID missingId = UUID.randomUUID();
            UserEntity userA = createTestUser();
            UserEntity userB = new UserEntity("other@devflow.io", hashedPassword, "Other Dev");
            ReflectionTestUtils.setField(userB, "id", otherId);

            when(userRepository.findAllById(Set.of(userId, otherId, missingId)))
                    .thenReturn(List.of(userA, userB));

            Map<UUID, UserSummary> result = authService.findUsers(
                    Arrays.asList(userId, null, otherId, userId, missingId));

            assertThat(result).containsOnlyKeys(userId, otherId);
            assertThat(result.get(userId).fullName()).isEqualTo(fullName);
            assertThat(result.get(otherId).fullName()).isEqualTo("Other Dev");
            verify(userRepository, times(1)).findAllById(Set.of(userId, otherId, missingId));
            verify(userRepository, never()).findById(any());
        }

        @Test
        @DisplayName("findUsers returns empty map without querying repository on null or empty input")
        void findUsers_emptySkipsQuery() {
            assertThat(authService.findUsers(null)).isEmpty();
            assertThat(authService.findUsers(List.of())).isEmpty();
            assertThat(authService.findUsers(Arrays.asList((UUID) null))).isEmpty();
            verifyNoInteractions(userRepository);
        }

        @Test
        @DisplayName("isWorkspaceMember should delegate to repository")
        void isWorkspaceMember_delegates() {
            UUID workspaceId = UUID.randomUUID();
            when(workspaceMemberRepository.existsByWorkspaceIdAndUserId(workspaceId, userId)).thenReturn(true);

            boolean isMember = authService.isWorkspaceMember(userId, workspaceId);

            assertThat(isMember).isTrue();
            verify(workspaceMemberRepository).existsByWorkspaceIdAndUserId(workspaceId, userId);
        }
    }
}
