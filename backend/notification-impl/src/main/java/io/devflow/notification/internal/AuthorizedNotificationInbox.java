package io.devflow.notification.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.notification.api.NotificationPage;
import io.devflow.notification.api.NotificationResponse;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Split inbox that shows an item only while its recipient still belongs to the item's workspace.
 * Membership is read from Auth before the local transaction, so an item of a workspace that appears
 * in between stays hidden until the next request.
 */
final class AuthorizedNotificationInbox implements NotificationInbox {
    private final NotificationRepository repository;
    private final AuthApi auth;
    private final TransactionTemplate read;
    private final TransactionTemplate write;

    AuthorizedNotificationInbox(NotificationRepository repository, AuthApi auth,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.auth = auth;
        this.read = new TransactionTemplate(transactionManager);
        this.read.setReadOnly(true);
        this.write = new TransactionTemplate(transactionManager);
    }

    @Override
    public NotificationPage list(UUID userId, int page, int size) {
        String workspaces = accessibleWorkspaces(userId);
        var rows = read.execute(status -> repository.listAccessible(userId, workspaces, page, size));
        return new NotificationPage(rows.stream().limit(size).toList(), page, size, rows.size() > size);
    }

    @Override
    public long unreadCount(UUID userId) {
        String workspaces = accessibleWorkspaces(userId);
        return read.execute(status -> repository.unreadCountAccessible(userId, workspaces));
    }

    @Override
    public NotificationResponse markRead(UUID userId, UUID id) {
        String workspaces = accessibleWorkspace(userId, id);
        return write.execute(status -> {
            repository.markReadAccessible(userId, workspaces, id, Instant.now());
            return repository.findAccessible(userId, workspaces, id)
                    .orElseThrow(() -> new NotificationException(404, "Notification not found."));
        });
    }

    @Override
    public int markAllRead(UUID userId) {
        String workspaces = accessibleWorkspaces(userId);
        return write.execute(status -> repository.markAllReadAccessible(userId, workspaces, Instant.now()));
    }

    @Override
    public void delete(UUID userId, UUID id) {
        String workspaces = accessibleWorkspace(userId, id);
        write.executeWithoutResult(status -> {
            if (repository.deleteAccessible(userId, workspaces, id) == 0) {
                throw new NotificationException(404, "NOTIFICATION_NOT_FOUND", "Notification not found.");
            }
        });
    }

    private String accessibleWorkspaces(UUID userId) {
        return accessible(userId, () -> repository.workspacesOf(userId));
    }

    /** A single item needs only the grants for the workspaces it names. */
    private String accessibleWorkspace(UUID userId, UUID id) {
        return accessible(userId, () -> repository.workspacesOf(userId, id));
    }

    private String accessible(UUID userId, Supplier<List<UUID>> workspaces) {
        try {
            return workspaces.get().stream().filter(Objects::nonNull)
                    .filter(workspace -> auth.isWorkspaceMember(userId, workspace))
                    .map(UUID::toString).collect(Collectors.joining(","));
        } catch (org.springframework.dao.DataAccessException | NotificationException known) {
            throw known;
        } catch (RuntimeException unavailable) {
            throw new NotificationException(503, "Notification dependencies are unavailable.", 5L);
        }
    }
}
