package io.devflow.auth.internal;

import io.devflow.auth.api.AuthResponse;
import io.devflow.auth.api.ChangePasswordRequest;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.VerificationTokenType;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.exception.ConflictException;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.passwordreset.PasswordChangedEmailRequestedEvent;
import io.devflow.auth.internal.repository.PersonalAccessTokenRepository;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.VerificationTokenRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.SessionRevocationService;
import io.devflow.auth.internal.security.StompSessionCloser;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.EmailLanguage;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Authenticated password change (M-003): verifies the current password outside any DB transaction, bumps
 * {@code users.token_version}, revokes all prior sessions/PATs/OAuth handoffs, closes STOMP sockets after commit,
 * queues a password-changed email, and returns a fresh {@link AuthResponse} for a brand-new session family.
 */
@Service
public class PasswordChangeService {

    private static final Logger log = LoggerFactory.getLogger(PasswordChangeService.class);

    private final UserRepository userRepository;
    private final VerificationTokenRepository tokenRepository;
    private final PersonalAccessTokenRepository accessTokenRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final RateLimiterService rateLimiterService;
    private final ObjectProvider<SessionRevocationService> sessionRevocationService;
    private final ObjectProvider<StompSessionCloser> stompSessionCloser;
    private final ApplicationEventPublisher eventPublisher;
    private final BrowserSessionService sessions;
    private final AuthService authService;
    private final AuthMetrics metrics;
    private final Clock clock;
    private final TransactionOperations transactionOperations;

    public PasswordChangeService(
            UserRepository userRepository,
            VerificationTokenRepository tokenRepository,
            PersonalAccessTokenRepository accessTokenRepository,
            RefreshTokenRepository refreshTokenRepository,
            PasswordEncoder passwordEncoder,
            RateLimiterService rateLimiterService,
            ObjectProvider<SessionRevocationService> sessionRevocationService,
            ObjectProvider<StompSessionCloser> stompSessionCloser,
            ApplicationEventPublisher eventPublisher,
            BrowserSessionService sessions,
            AuthService authService,
            AuthMetrics metrics,
            Clock clock,
            TransactionOperations transactionOperations) {
        this.userRepository = userRepository;
        this.tokenRepository = tokenRepository;
        this.accessTokenRepository = accessTokenRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiterService = rateLimiterService;
        this.sessionRevocationService = sessionRevocationService;
        this.stompSessionCloser = stompSessionCloser;
        this.eventPublisher = eventPublisher;
        this.sessions = sessions;
        this.authService = authService;
        this.metrics = metrics;
        this.clock = clock;
        this.transactionOperations = transactionOperations;
    }

    public AuthResponse changePassword(UserPrincipal principal, ChangePasswordRequest request, String userAgent) {
        UUID userId = principal.getId();
        rateLimiterService.checkRateLimit(RateLimitProperties.CHANGE_PASSWORD, userId.toString());

        // Verify current password and hash the new one outside any DB transaction so no pooled connection is held.
        UserEntity current = userRepository.findById(userId)
                .filter(UserEntity::isActive)
                .orElseThrow(() -> new InvalidTokenException("This account no longer exists."));
        String existingHash = current.getPasswordHash();
        if (existingHash == null) {
            metrics.passwordChanged("password_not_set");
            throw new ConflictException("PASSWORD_NOT_SET",
                    "This account does not have a password yet. Use \"Forgot password\" to set one.");
        }
        if (!passwordEncoder.matches(request.currentPassword(), existingHash)) {
            metrics.passwordChanged("invalid_current");
            throw new AuthProblemException(HttpStatus.FORBIDDEN, "INVALID_CURRENT_PASSWORD",
                    "Current password is incorrect.");
        }
        String newPasswordHash = passwordEncoder.encode(request.newPassword());

        return transactionOperations.execute(status -> {
            UserEntity locked = sessions.requireLiveSession(
                    userId, principal.getTokenVersion(), principal.getSessionId());
            String lockedHash = locked.getPasswordHash();
            if (lockedHash == null) {
                metrics.passwordChanged("password_not_set");
                throw new ConflictException("PASSWORD_NOT_SET",
                        "This account does not have a password yet. Use \"Forgot password\" to set one.");
            }
            if (!lockedHash.equals(existingHash)
                    && !passwordEncoder.matches(request.currentPassword(), lockedHash)) {
                metrics.passwordChanged("invalid_current");
                throw new AuthProblemException(HttpStatus.FORBIDDEN, "INVALID_CURRENT_PASSWORD",
                        "Current password is incorrect.");
            }

            Instant now = clock.instant();
            String email = locked.getEmail();
            String fullName = locked.getFullName();

            locked.changePassword(newPasswordHash, now);
            userRepository.saveAndFlush(locked);

            tokenRepository.invalidateActiveTokens(userId, VerificationTokenType.PASSWORD_RESET, now);
            tokenRepository.invalidateActiveTokens(userId, VerificationTokenType.OAUTH_HANDOFF, now);
            tokenRepository.invalidateActiveTokens(userId, VerificationTokenType.OAUTH_MOBILE_HANDOFF, now);
            int revokedPats = accessTokenRepository.revokeAllForUser(userId, now);
            refreshTokenRepository.revokeAllForUser(userId, now);

            AuthResponse fresh = authService.newBrowserFamily(locked, BrowserDeviceLabel.fromUserAgent(userAgent), now);

            signOutEverywhereAfterCommit(userId);
            eventPublisher.publishEvent(new PasswordChangedEmailRequestedEvent(userId, email, fullName, now,
                    EmailLanguage.of(request.language())));
            metrics.passwordChanged("success");
            log.info("User {} changed password; prior sessions rotated and {} access tokens revoked",
                    userId, revokedPats);
            return fresh;
        });
    }

    private void signOutEverywhereAfterCommit(UUID userId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sessionRevocationService.ifAvailable(cache -> cache.evict(userId));
                stompSessionCloser.ifAvailable(sockets -> sockets.closeSessions(userId, "password change"));
            }
        });
    }
}
