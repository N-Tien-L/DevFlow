package io.devflow.ai.api;

import jakarta.validation.constraints.Pattern;
import java.util.List;

/**
 * One action of the assistant on a task. The server owns the instruction of each action.
 *
 * @param action   name of the action; an unknown name is refused
 * @param history  earlier turns of the conversation, untrusted and cut to the limits of the chat
 * @param revision a change that the person asked for, with the draft it is about; untrusted. It counts even when the
 *                 chat history is turned off
 * @param timeZone IANA zone of the reader, or {@code null} for the configured default
 * @param titleOnly propose a checklist although the task holds nothing but its title
 */
public record AssistantActionRequest(
        String action,
        @Pattern(regexp = "en|vi", message = "language must be en or vi") String language,
        List<ChatTurn> history,
        ChatTurn revision,
        String timeZone,
        boolean titleOnly) {

    public AssistantActionRequest(String action, String language, List<ChatTurn> history, ChatTurn revision) {
        this(action, language, history, revision, null);
    }

    public AssistantActionRequest(String action, String language, List<ChatTurn> history, ChatTurn revision,
            String timeZone) {
        this(action, language, history, revision, timeZone, false);
    }
}
