package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.entity.WorkspaceErasureReceiptEntity;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.exception.InvalidFieldException;
import io.devflow.auth.internal.exception.WorkspaceErasureUnavailableException;
import io.devflow.auth.internal.exception.WorkspaceNameMismatchException;
import io.devflow.auth.internal.exception.WorkspacePermissionDeniedException;
import io.devflow.auth.internal.repository.WorkspaceErasureReceiptRepository;
import io.devflow.auth.internal.repository.WorkspaceInvitationRepository;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.common.event.WorkspaceErasureRequestedEvent;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owner-only confirmed workspace deletion (T-064). One transaction holds the exclusive {@code 0x7064}
 * lifecycle lock, locks {@code workspaces} then {@code workspace_members}, verifies the exact NFC name,
 * publishes the synchronous 4-participant erasure event, deletes Auth rows, and writes an anonymous 90-day
 * receipt. Any participant/lock/outbox failure rolls the entire deletion back.
 */
@Service
public class WorkspaceDeletionService {

    public static final Duration RECEIPT_TTL = Duration.ofDays(90);

    private static final Logger log = LoggerFactory.getLogger(WorkspaceDeletionService.class);

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceInvitationRepository invitationRepository;
    private final WorkspaceSecurityAuditEventRepository securityAuditRepository;
    private final WorkspaceErasureReceiptRepository receiptRepository;
    private final WorkspaceLifecycleLock workspaceLifecycleLock;
    private final RateLimiterService rateLimiterService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;
    private DeferredErasure deferred;

    public WorkspaceDeletionService(
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository workspaceMemberRepository,
            WorkspaceInvitationRepository invitationRepository,
            WorkspaceSecurityAuditEventRepository securityAuditRepository,
            WorkspaceErasureReceiptRepository receiptRepository,
            WorkspaceLifecycleLock workspaceLifecycleLock,
            RateLimiterService rateLimiterService,
            ApplicationEventPublisher eventPublisher,
            Clock clock) {
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.invitationRepository = invitationRepository;
        this.securityAuditRepository = securityAuditRepository;
        this.receiptRepository = receiptRepository;
        this.workspaceLifecycleLock = workspaceLifecycleLock;
        this.rateLimiterService = rateLimiterService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Autowired(required = false)
    void setDeferredErasure(DeferredErasure deferred) {
        this.deferred = deferred;
    }

    /** @return whether everything is erased. Otherwise {@link DeferredErasure} erases the rest and writes the receipt. */
    @Transactional
    public boolean deleteWorkspace(UUID actorId, UUID workspaceId, String confirmationName) {
        rateLimiterService.checkRateLimit(RateLimitProperties.WORKSPACE_DELETE, actorId.toString());
        if (confirmationName == null || confirmationName.isBlank()) {
            throw new InvalidFieldException("confirmationName", "confirmationName is required.");
        }
        try {
            // Exact lock order: exclusive lifecycle lock (level 2) -> workspaces row -> workspace_members row.
            workspaceLifecycleLock.lockExclusive(workspaceId);
            WorkspaceEntity workspace = workspaceRepository.findByIdForUpdate(workspaceId)
                    .orElseThrow(WorkspaceAccessService::denied);
            WorkspaceMemberEntity membership = workspaceMemberRepository
                    .findByWorkspaceIdAndUserIdForUpdate(workspaceId, actorId)
                    .orElseThrow(WorkspaceAccessService::denied);
            if (!WorkspaceAccessService.isOwner(actorId, workspace.getOwner().getId(), membership)) {
                throw WorkspaceAccessService.denied();
            }

            String normalizedConfirmation = Normalizer.normalize(confirmationName, Normalizer.Form.NFC);
            String normalizedStoredName = Normalizer.normalize(workspace.getName(), Normalizer.Form.NFC);
            if (!normalizedConfirmation.equals(normalizedStoredName)) {
                throw new WorkspaceNameMismatchException("Workspace confirmation name does not match.");
            }

            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            if (deferred == null) {
                eraseEverywhere(workspaceId, now);
            } else {
                deferred.workspace(workspaceId);
            }

            securityAuditRepository.deleteByWorkspaceId(workspaceId);
            workspaceMemberRepository.deleteByWorkspaceId(workspaceId);
            invitationRepository.deleteByWorkspaceId(workspaceId);
            workspaceRepository.deleteAllByIdIn(List.of(workspaceId));
            if (deferred != null) {
                log.info("Workspace deleted, the other services follow");
                return false;
            }
            LocalDate erasedOn = LocalDate.ofInstant(now, ZoneOffset.UTC);
            receiptRepository.saveAndFlush(new WorkspaceErasureReceiptEntity(
                    erasedOn,
                    WorkspaceErasureReceiptEntity.ACTION_WORKSPACE_DELETED,
                    now.plus(RECEIPT_TTL),
                    now));
            log.info("Workspace deleted with receipt");
            return true;
        } catch (WorkspacePermissionDeniedException | WorkspaceNameMismatchException ex) {
            throw ex;
        } catch (WorkspaceErasureUnavailableException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            log.warn("Workspace erasure failed workspaceId={} exceptionType={}",
                    workspaceId, ex.getClass().getSimpleName());
            throw new WorkspaceErasureUnavailableException();
        }
    }

    private void eraseEverywhere(UUID workspaceId, Instant now) {
        WorkspaceErasureRequestedEvent event = new WorkspaceErasureRequestedEvent(workspaceId, now);
        try {
            eventPublisher.publishEvent(event);
        } catch (RuntimeException ex) {
            log.warn("Workspace erasure participant failed workspaceId={} exceptionType={}",
                    workspaceId, ex.getClass().getSimpleName());
            throw new WorkspaceErasureUnavailableException();
        }
        if (!event.isComplete()) {
            log.warn("Workspace erasure incomplete workspaceId={} missing={} duplicated={}",
                    workspaceId, event.missingParticipants(), event.duplicatedParticipants());
            throw new WorkspaceErasureUnavailableException();
        }
    }
}
