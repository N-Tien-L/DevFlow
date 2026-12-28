package io.devflow.auth.internal;

import io.devflow.auth.api.DeleteAccountRequest;
import io.devflow.auth.internal.entity.AccountDeletionAuditEntity;
import io.devflow.auth.internal.entity.UserEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.exception.InvalidTokenException;
import io.devflow.auth.internal.exception.OwnershipTransferRequiredException;
import io.devflow.auth.internal.exception.ReauthenticationFailedException;
import io.devflow.auth.internal.oauth.OAuthGrantService;
import io.devflow.auth.internal.repository.AccountDeletionAuditRepository;
import io.devflow.auth.internal.repository.UserRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.security.SessionRevocationService;
import io.devflow.auth.internal.security.StompSessionCloser;
import io.devflow.auth.internal.support.AuthMetrics;
import io.devflow.auth.internal.support.LogMasking;
import io.devflow.auth.internal.workspace.DeferredErasure;
import io.devflow.auth.internal.workspace.WorkspaceLifecycleLock;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Account erasure (GDPR right to erasure, T-009).
 *
 * <p>In one transaction: re-checks the password, refuses while the user still owns a workspace with other
 * members, deletes the workspaces the user is alone in, deletes invitations addressed to the user's email,
 * deletes the user (memberships, verification tokens and personal access tokens cascade) and writes a PII-free
 * audit row. {@code workspace.deleted} and {@code user.account_deleted} are published so the other modules
 * remove or anonymise their data once this commits.
 *
 * <p>Sessions: with the user row gone, refresh and personal access tokens no longer authenticate, and
 * {@link SessionRevocationService} treats access tokens of a missing user as revoked. After commit the cached
 * token version is dropped and the user's open STOMP sockets on this instance are closed.
 *
 * <p>Lock order is users, then workspaces, then their member/invitation rows, as in the other Auth writes.
 */
@Service
public class AccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);

    private final UserRepository userRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceInvitationRepository invitationRepository;
    private final WorkspaceSecurityAuditEventRepository workspaceAuditRepository;
    private final WorkspaceLifecycleLock workspaceLifecycleLock;
    private final AccountDeletionAuditRepository auditRepository;
    private final PasswordEncoder passwordEncoder;
    private final RateLimiterService rateLimiterService;
    private final SessionRevocationService sessionRevocationService;
    private final ObjectProvider<StompSessionCloser> stompSessionCloser;
    private final ApplicationEventPublisher eventPublisher;
    private final AuthMetrics metrics;
    private final Clock clock;
    private final OAuthGrantService grantService;
    private DeferredErasure deferred;

    public AccountDeletionService(
            UserRepository userRepository,
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository workspaceMemberRepository,
            WorkspaceInvitationRepository invitationRepository,
            WorkspaceSecurityAuditEventRepository workspaceAuditRepository,
            WorkspaceLifecycleLock workspaceLifecycleLock,
            AccountDeletionAuditRepository auditRepository,
            PasswordEncoder passwordEncoder,
            RateLimiterService rateLimiterService,
            SessionRevocationService sessionRevocationService,
            ObjectProvider<StompSessionCloser> stompSessionCloser,
            ApplicationEventPublisher eventPublisher,
            AuthMetrics metrics,
            Clock clock,
            OAuthGrantService grantService) {
        this.userRepository = userRepository;
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.invitationRepository = invitationRepository;
        this.workspaceAuditRepository = workspaceAuditRepository;
        this.workspaceLifecycleLock = workspaceLifecycleLock;
        this.auditRepository = auditRepository;
        this.passwordEncoder = passwordEncoder;
        this.rateLimiterService = rateLimiterService;
        this.sessionRevocationService = sessionRevocationService;
        this.stompSessionCloser = stompSessionCloser;
        this.eventPublisher = eventPublisher;
        this.metrics = metrics;
        this.clock = clock;
        this.grantService = grantService;
    }

    @Autowired(required = false)
    void setDeferredErasure(DeferredErasure deferred) {
        this.deferred = deferred;
    }

    /**
     * Erases the caller's account.
     *
     * @return whether the other modules take part in this process. Otherwise {@link DeferredErasure} reaches them later.
     * @param clientIp caller IP; only its truncated form is stored
     * @throws ReauthenticationFailedException    wrong password, or an expired, used or foreign GitHub
     *                                            re-authentication grant (HTTP 403)
     * @throws OwnershipTransferRequiredException still owns workspaces with other members (HTTP 409)
     */
    @Transactional
    public boolean deleteAccount(UUID actorId, DeleteAccountRequest request, String clientIp) {
        // Per user, so it also caps password guessing through this endpoint.
        rateLimiterService.checkRateLimit(RateLimitProperties.ACCOUNT_DELETE, actorId.toString());

        UserEntity user = userRepository.findByIdForUpdate(actorId)
                .orElseThrow(() -> new InvalidTokenException("This account no longer exists."));
        if (!reauthenticated(user, request)) {
            metrics.accountDeleted("reauthentication_failed");
            throw new ReauthenticationFailedException();
        }

        String email = user.getEmail();
        lockAffectedWorkspaces(actorId, email);

        List<UUID> soleWorkspaces = new ArrayList<>();
        List<OwnershipTransferRequiredException.BlockingWorkspace> blocking = new ArrayList<>();
        for (WorkspaceEntity workspace : workspaceRepository.findAllByOwnerIdForUpdateByIdAsc(actorId)) {
            long otherMembers = workspaceMemberRepository.countByWorkspaceIdAndUserIdNot(workspace.getId(), actorId);
            if (otherMembers == 0) {
                soleWorkspaces.add(workspace.getId());
            } else {
                blocking.add(new OwnershipTransferRequiredException.BlockingWorkspace(
                        workspace.getId(), workspace.getName(), otherMembers));
            }
        }
        if (!blocking.isEmpty()) {
            metrics.accountDeleted("ownership_transfer_required");
            throw new OwnershipTransferRequiredException(blocking);
        }

        if (!soleWorkspaces.isEmpty()) {
            workspaceAuditRepository.deleteByWorkspaceIdIn(soleWorkspaces);
            workspaceMemberRepository.deleteByWorkspaceIdIn(soleWorkspaces);
            invitationRepository.deleteByWorkspaceIdIn(soleWorkspaces);
            workspaceRepository.deleteAllByIdIn(soleWorkspaces);
        }
        // Remove remaining memberships FIRST (blocks on any in-flight FOR UPDATE membership writers
        // such as updateMemberRole/removeMember so their audit rows commit before anonymization).
        workspaceMemberRepository.deleteByUserId(actorId);
        // Synchronous Auth audit anonymization in id ASC order (T-064).
        workspaceAuditRepository.anonymizeActorAndSubject(actorId, DeletedUser.ID);
        int invitations = invitationRepository.deleteAllByEmail(email);
        userRepository.deleteAccount(actorId);

        Instant now = clock.instant();
        auditRepository.save(new AccountDeletionAuditEntity(actorId, now, LogMasking.maskIp(clientIp),
                soleWorkspaces.size()));
        signOutAfterCommit(actorId);
        // Inside this transaction: the consumers record durable cleanup work atomically with the deletion
        // and do the cleanup itself after commit.
        if (deferred == null) {
            soleWorkspaces.forEach(workspaceId ->
                    eventPublisher.publishEvent(new WorkspaceDeletedEvent(workspaceId, actorId, now)));
            eventPublisher.publishEvent(new UserAccountDeletedEvent(actorId, now));
        } else {
            soleWorkspaces.forEach(deferred::workspace);
            deferred.user(actorId);
        }

        metrics.accountDeleted("success");
        log.info("User {} erased their account ({} sole-owned workspaces and {} invitations deleted)",
                actorId, soleWorkspaces.size(), invitations);
        return deferred == null;
    }

    private void lockAffectedWorkspaces(UUID actorId, String email) {
        List<UUID> owned = workspaceRepository.findIdsByOwnerIdOrderByIdAsc(actorId);
        List<UUID> affected = new ArrayList<>(workspaceMemberRepository.findWorkspaceIdsByUserId(actorId));
        affected.addAll(workspaceAuditRepository.findWorkspaceIdsForAnonymization(actorId));
        affected.addAll(invitationRepository.findWorkspaceIdsAffectedByAccountDeletion(actorId, email));
        // Workspace erasure holds an exclusive lifecycle lock while deleting Board and then Auth records.
        // Fence the Auth rows account erasure will touch, including references in former workspaces.
        workspaceLifecycleLock.lockForAccountDeletion(owned, affected);
    }

    /**
     * Exactly one credential is present (validated on the request). A GitHub grant is consumed inside this
     * transaction, so a deletion refused later (ownership transfer) leaves it unused.
     */
    private boolean reauthenticated(UserEntity user, DeleteAccountRequest request) {
        if (request.hasReauthToken()) {
            // GitHub re-authentication is the fallback for accounts with no other secret (design D3, Risks).
            return user.getPasswordHash() == null && grantService.consumeReauth(request.reauthToken(), user.getId());
        }
        // A GitHub-only account has no password to match (BCrypt would only log a warning for a null hash).
        return user.getPasswordHash() != null && passwordEncoder.matches(request.password(), user.getPasswordHash());
    }

    private void signOutAfterCommit(UUID userId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sessionRevocationService.evict(userId);
                // Off this thread: the transaction releases its connection only after this callback returns.
                stompSessionCloser.ifAvailable(sockets -> sockets.closeSessions(userId, "account deletion"));
            }
        });
    }
}
