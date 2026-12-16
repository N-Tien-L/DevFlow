package io.devflow.notification.internal;

import java.util.UUID;

/**
 * One normalized alert ready to render (T-063, design D11).
 *
 * <p>Built by the enqueue listeners from a domain event plus {@code BoardApi} lookups. It carries no
 * credential: {@code repositoryLink} is the public repository/PR URL of the event, never a webhook URL.
 *
 * @param family event family; {@code null} only for an unclassified sample
 * @param workspaceName workspace display name shown as context
 * @param boardId board the task lives on, used for the DevFlow deep link
 * @param taskId stable task identifier shown in every message
 * @param taskTitle task title, attacker-controlled and therefore neutralised on render
 * @param repository {@code owner/name} of the repository when the event carries one
 * @param repositoryLink public repository or pull request URL when the event carries one
 * @param summary reason or short summary of the event
 */
record ChatWebhookMessage(ChatWebhookEventFamily family, String workspaceName, UUID boardId, UUID taskId,
        String taskTitle, String repository, String repositoryLink, String summary) {
}
