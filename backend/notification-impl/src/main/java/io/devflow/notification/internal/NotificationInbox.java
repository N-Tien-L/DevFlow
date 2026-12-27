package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationPage;
import io.devflow.notification.api.NotificationResponse;
import java.util.UUID;

/** The recipient's own inbox, as the REST controller uses it. */
interface NotificationInbox {
    NotificationPage list(UUID userId, int page, int size);

    long unreadCount(UUID userId);

    NotificationResponse markRead(UUID userId, UUID id);

    int markAllRead(UUID userId);

    void delete(UUID userId, UUID id);
}
