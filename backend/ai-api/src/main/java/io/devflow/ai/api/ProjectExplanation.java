package io.devflow.ai.api;

import java.util.List;

/**
 * What the AI makes of figures the reader already sees.
 *
 * @param text     plain text
 * @param taskKeys the tasks it was given
 */
public record ProjectExplanation(String text, List<String> taskKeys) {
}
