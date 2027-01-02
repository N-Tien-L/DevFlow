package io.devflow.ai.api;

import java.util.List;
import java.util.UUID;

/**
 * A card that a member may edit and confirm. Nothing of it is stored.
 *
 * @param kind     CHECKLIST, TEXT, FIX or COMMENT
 * @param answerId names a checklist answer in a later report of what became of it; null when there is none
 */
public record AssistantActionResponse(String action, String kind, String text, List<String> items, Fix fix,
        UUID answerId) {

    public AssistantActionResponse(String action, String kind, String text, List<String> items, Fix fix) {
        this(action, kind, text, items, fix, null);
    }

    public record Fix(String sign, String cause, String summary, String reference) {}
}
