package io.devflow.ai.api;

import java.util.List;

/**
 * A card that a member may edit and confirm. Nothing of it is stored.
 *
 * @param kind CHECKLIST, TEXT, FIX or COMMENT
 */
public record AssistantActionResponse(String action, String kind, String text, List<String> items, Fix fix) {

    public record Fix(String sign, String cause, String summary, String reference) {}
}
