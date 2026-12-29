package io.devflow.notification.internal;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What the emails and the cleanup jobs ask Auth and Board when those run as other services.
 *
 * <p>Every method either answers for all requested IDs or throws {@link Unavailable}. A target that is missing from
 * the result was reported as absent by its owner. It is never the result of a failed or incomplete answer.
 */
public interface NotificationOwnerAnswers {

    /** Auth or Board gave no usable answer, so nothing may be sent, decided or removed. */
    class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    /** The same answers under one new deadline for all reads of a decision. */
    NotificationOwnerAnswers withDeadline();

    boolean workspaceExists(UUID workspace);

    /** Empty unless the account is active and its address is verified. */
    Optional<String> verifiedEmail(UUID user);

    Set<UUID> activeMembers(UUID workspace, Set<UUID> users);

    /** The board of every task that is not archived, on a board that is not archived. */
    Map<UUID, UUID> activeTaskBoards(UUID workspace, Set<UUID> tasks);

    /** Empty when Board does not know the task in this workspace. */
    Optional<String> taskTitle(UUID workspace, UUID task);

    /** Includes members whose account is not active. */
    Set<UUID> existingMembers(UUID workspace, Set<UUID> users);

    /** Includes archived tasks. */
    Set<UUID> existingTasks(UUID workspace, Set<UUID> tasks);

    /** Includes archived boards. */
    Set<UUID> existingBoards(UUID workspace, Set<UUID> boards);
}
