package io.devflow.board.api;

/**
 * One checklist item of a task as other modules read it: its title and whether it is ticked.
 *
 * @param title item text in display order
 * @param done  whether the item is ticked
 */
public record TaskChecklistItem(String title, boolean done) {
}
