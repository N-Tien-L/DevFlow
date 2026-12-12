package io.devflow.common.event;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@code task.commented} — published by Board after a comment transaction commits and consumed by Notification
 * (ARCHITECTURE.md Section 4). The event carries only the bounded comment context needed for in-app alerts: never the
 * full comment, rendered labels, or user profile data.
 *
 * @param taskId           task the comment belongs to
 * @param boardId          owning board id
 * @param workspaceId      workspace id used for the recipient membership recheck
 * @param taskKey          stable human-readable task key, e.g. {@code T-001}
 * @param commentId        persisted comment id
 * @param eventId          stable event id for this comment; equals {@code commentId}
 * @param actorId          authenticated author of the comment, never notified
 * @param assigneeId       current task assignee at comment time; null when unassigned
 * @param mentionedUserIds validated workspace members named by the comment, at most 10 distinct ids
 * @param excerpt          plain-text excerpt of the sanitized comment, at most 160 Unicode code points
 * @param occurredAt       publication time
 */
public record TaskCommentedEvent(
        UUID taskId,
        UUID boardId,
        UUID workspaceId,
        String taskKey,
        UUID commentId,
        UUID eventId,
        UUID actorId,
        UUID assigneeId,
        List<UUID> mentionedUserIds,
        String excerpt,
        Instant occurredAt)
        implements DevFlowEvent {

    /** Maximum length of the notification excerpt in Unicode code points. */
    public static final int MAX_EXCERPT_CODE_POINTS = 160;

    public TaskCommentedEvent {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(boardId, "boardId");
        Objects.requireNonNull(workspaceId, "workspaceId");
        Objects.requireNonNull(taskKey, "taskKey");
        Objects.requireNonNull(commentId, "commentId");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(mentionedUserIds, "mentionedUserIds");
        Objects.requireNonNull(excerpt, "excerpt");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (excerpt.codePointCount(0, excerpt.length()) > MAX_EXCERPT_CODE_POINTS) {
            throw new IllegalArgumentException("excerpt exceeds " + MAX_EXCERPT_CODE_POINTS + " code points");
        }
        mentionedUserIds = List.copyOf(mentionedUserIds);
    }

    /** Truncates sanitized comment text to the event excerpt bound without splitting a surrogate pair. */
    public static String excerptOf(String content) {
        Objects.requireNonNull(content, "content");
        if (content.codePointCount(0, content.length()) <= MAX_EXCERPT_CODE_POINTS) {
            return content;
        }
        return content.substring(0, content.offsetByCodePoints(0, MAX_EXCERPT_CODE_POINTS));
    }

    @Override
    public String eventType() {
        return EventTypes.TASK_COMMENTED;
    }
}
