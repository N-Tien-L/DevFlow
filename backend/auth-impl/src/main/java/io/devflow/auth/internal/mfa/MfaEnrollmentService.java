package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.BrowserSessionService;
import io.devflow.auth.internal.entity.IdentityProvider;
import io.devflow.auth.internal.entity.OAuthIntent;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.auth.internal.mfa.MfaSeedProtection.Purpose;
import io.devflow.auth.internal.oauth.GitHubIdentityService;
import io.devflow.auth.internal.oauth.GitHubProfile;
import io.devflow.auth.internal.oauth.OAuthFailure;
import io.devflow.auth.internal.oauth.OAuthFlowService;
import io.devflow.auth.internal.oauth.OAuthGrantService;
import io.devflow.auth.internal.repository.RefreshTokenRepository;
import io.devflow.auth.internal.repository.UserIdentityRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.security.SessionRevocationService;
import io.devflow.auth.internal.security.StompSessionCloser;
import io.devflow.auth.internal.security.UserPrincipal;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.AuthMutationTransaction;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class MfaEnrollmentService {

    private static final Logger log = LoggerFactory.getLogger(MfaEnrollmentService.class);
    private static final Duration SETUP_TTL = Duration.ofMinutes(10);

    private final BrowserSessionService sessions;
    private final RefreshTokenRepository refreshTokens;
    private final ObjectProvider<SessionRevocationService> revocations;
    private final ObjectProvider<StompSessionCloser> sockets;
    private final PasswordEncoder passwords;
    private final UserRepository users;
    private final TransactionOperations transactions;
    private final OAuthFlowService oauthFlows;
    private final OAuthGrantService oauthGrants;
    private final UserIdentityRepository identities;
    private final MfaFactors factors;
    private final MfaRecoveryCodes recoveryCodes;
    private final MfaSeedProtection seeds;
    private final MfaEntropy entropy;
    private final ObjectProvider<MfaSignInEnforcement> signInEnforcement;
    private final AuthMetrics metrics;
    private final Clock clock;

    MfaEnrollmentService(BrowserSessionService sessions, RefreshTokenRepository refreshTokens,
                         ObjectProvider<SessionRevocationService> revocations, ObjectProvider<StompSessionCloser> sockets, PasswordEncoder passwords,
                         UserRepository users, TransactionOperations transactions,
                         OAuthFlowService oauthFlows, OAuthGrantService oauthGrants, UserIdentityRepository identities,
                         MfaFactors factors, MfaRecoveryCodes recoveryCodes, MfaSeedProtection seeds, MfaEntropy entropy,
                         ObjectProvider<MfaSignInEnforcement> signInEnforcement, AuthMetrics metrics, Clock clock) {
        this.sessions = sessions;
        this.refreshTokens = refreshTokens;
        this.revocations = revocations;
        this.sockets = sockets;
        this.passwords = passwords;
        this.users = users;
        this.transactions = transactions;
        this.oauthFlows = oauthFlows;
        this.oauthGrants = oauthGrants;
        this.identities = identities;
        this.factors = factors;
        this.recoveryCodes = recoveryCodes;
        this.seeds = seeds;
        this.entropy = entropy;
        this.signInEnforcement = signInEnforcement;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public MfaFactors.Settings settings(UUID owner) {
        return factors.settings(owner);
    }

    public OAuthFlowService.StartedFlow authorizeGitHub(UserPrincipal caller) {
        return AuthMutationTransaction.execute(transactions, status -> startGitHubFlow(caller));
    }

    private OAuthFlowService.StartedFlow startGitHubFlow(UserPrincipal caller) {
        UserEntity owner = liveOwner(caller);
        requireOpen(owner.getId());
        if (identities.findByUserIdAndProvider(owner.getId(), IdentityProvider.GITHUB).isEmpty()) {
            throw new AuthProblemException(HttpStatus.NOT_FOUND, GitHubIdentityService.NOT_LINKED,
                    "No GitHub identity is linked to this account.");
        }
        return oauthFlows.start(OAuthIntent.MFA_ENROLLMENT, owner, caller.getSessionId());
    }

    @Transactional
    public String issueGitHubProof(OAuthFlowService.ConsumedFlow flow, GitHubProfile profile) {
        if (flow.intent() != OAuthIntent.MFA_ENROLLMENT || flow.sessionTokenVersion() == null) {
            throw OAuthFailure.stateInvalid();
        }
        try {
            UserEntity owner = sessions.requireLiveSession(flow.userId(), flow.sessionTokenVersion(), flow.familyId());
            requireOpen(owner.getId());
            identities.findByUserIdAndProvider(owner.getId(), IdentityProvider.GITHUB)
                    .filter(identity -> identity.getProviderUserId().equals(profile.idAsString()))
                    .orElseThrow(OAuthFailure::stateInvalid);
            return oauthGrants.issueMfaEnrollmentProof(owner, flow.familyId());
        } catch (AuthProblemException invalid) {
            throw OAuthFailure.stateInvalid();
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Provisioning start(UserPrincipal caller, String password, String proof) {
        // The scalar query releases its connection before the expensive password check.
        String verifiedHash = null;
        if (password != null) {
            String hash = users.findLoginSnapshotById(caller.getId())
                    .filter(UserRepository.LoginSnapshot::isActive)
                    .filter(snapshot -> snapshot.tokenVersion() == caller.getTokenVersion())
                    .map(UserRepository.LoginSnapshot::passwordHash).orElse(null);
            if (hash != null && passwords.matches(password, hash)) {
                verifiedHash = hash;
            }
        }
        String passwordHash = verifiedHash;
        return AuthMutationTransaction.execute(transactions,
                status -> storeEnrollment(caller, password != null, passwordHash, proof));
    }

    private Provisioning storeEnrollment(UserPrincipal caller, boolean passwordSupplied, String verifiedHash,
                                         String proof) {
        UserEntity owner = liveOwner(caller);
        UUID ownerId = owner.getId();
        requireOpen(ownerId);
        if (passwordSupplied) {
            if (verifiedHash == null || !Objects.equals(verifiedHash, owner.getPasswordHash())) {
                throw new AuthProblemException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials.");
            }
        } else if (!oauthGrants.consumeMfaEnrollmentProof(proof, ownerId, caller.getSessionId(), owner.getTokenVersion())) {
            throw new AuthProblemException(HttpStatus.UNAUTHORIZED, OAuthFailure.STATE_INVALID,
                    "GitHub proof has expired or is invalid.");
        }

        UUID enrollment = UUID.randomUUID();
        Instant expiresAt = clock.instant().truncatedTo(ChronoUnit.MICROS).plus(SETUP_TTL);
        byte[] seed = entropy.bytes(MfaTotp.SEED_BYTES);
        try {
            String manualKey = MfaTotp.manualKey(seed);
            Provisioning provisioning = new Provisioning(enrollment, expiresAt, manualKey,
                    MfaTotp.provisioningUri(manualKey, owner.getEmail()));
            factors.start(ownerId, enrollment, caller.getSessionId(), owner.getTokenVersion(), expiresAt, seed);
            auditAfterCommit("enrollment_started", ownerId);
            return provisioning;
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
    }

    public RecoveryBatch confirm(UserPrincipal caller, UUID enrollment, String code) {
        return AuthMutationTransaction.execute(transactions, status -> activate(caller, enrollment, code));
    }

    private RecoveryBatch activate(UserPrincipal caller, UUID enrollment, String code) {
        UserEntity owner = liveOwner(caller);
        UUID ownerId = owner.getId();
        requireOpen(ownerId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        MfaFactors.PendingEnrollment setup = factors.pending(ownerId, enrollment, caller.getSessionId(),
                owner.getTokenVersion(), now).orElseThrow(MfaProblems::invalidEnrollment);
        byte[] seed = seeds.decrypt(ownerId, Purpose.PENDING, setup.seed());
        try {
            long step = MfaTotp.verify(seed, code, now, -1);
            factors.activate(ownerId, seed, step, now);
        } finally {
            Arrays.fill(seed, (byte) 0);
        }
        RecoveryBatch result = new RecoveryBatch(recoveryCodes.replace(ownerId, now));
        factors.deletePending(ownerId);
        owner.revokeSessions();
        refreshTokens.revokeAllForUser(ownerId, now);
        auditAfterCommit("activated", ownerId);
        afterCommit("activation_cache_eviction", () -> revocations.ifAvailable(cache -> cache.evict(ownerId)));
        afterCommit("activation_socket_cleanup", () -> sockets.ifAvailable(closer -> closer.closeSessions(ownerId, "MFA activation")));
        return result;
    }

    public RecoveryBatch replace(UserPrincipal caller, String code) {
        return AuthMutationTransaction.execute(transactions, status -> replaceCodes(caller, code));
    }

    private RecoveryBatch replaceCodes(UserPrincipal caller, String code) {
        UserEntity owner = liveOwner(caller);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        seeds.requireReady();
        factors.consumeTotp(owner.getId(), code, now);
        RecoveryBatch result = new RecoveryBatch(recoveryCodes.replace(owner.getId(), now));
        auditAfterCommit("codes_replaced", owner.getId());
        return result;
    }

    private void auditAfterCommit(String operation, UUID actorId) {
        String correlationId = MDC.get("correlationId");
        afterCommit("settings_audit", () -> {
            log.info("MFA settings changed operation={} actorId={} correlationId={}", operation, actorId, correlationId);
            metrics.mfaSettings(operation);
        });
    }

    private void afterCommit(String operation, Runnable action) {
        String correlationId = MDC.get("correlationId");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    action.run();
                } catch (RuntimeException failure) {
                    log.warn("MFA post-commit operation failed operation={} correlationId={}", operation, correlationId);
                }
            }
        });
    }

    private UserEntity liveOwner(UserPrincipal caller) {
        return sessions.requireLiveSession(caller.getId(), caller.getTokenVersion(), caller.getSessionId());
    }

    private void requireOpen(UUID owner) {
        if (factors.enabled(owner)) {
            throw MfaProblems.alreadyEnabled();
        }
        MfaSignInEnforcement enforcement = signInEnforcement.getIfUnique();
        if (enforcement == null || !enforcement.isEnforced()) {
            throw MfaProblems.unavailable();
        }
        seeds.requireReady();
    }

    public record Provisioning(UUID enrollmentId, Instant expiresAt, String manualKey, String provisioningUri) {
        @Override
        public String toString() {
            return "Provisioning[enrollmentId=" + enrollmentId + ", expiresAt=" + expiresAt + "]";
        }
    }

    public record RecoveryBatch(List<String> recoveryCodes) {
        @Override
        public String toString() {
            return "RecoveryBatch[codes=redacted]";
        }
    }
}
