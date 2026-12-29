package io.devflow.ai.api;

/**
 * One earlier question of the chat and its answer. The browser keeps the turns and sends them along, so both texts are
 * untrusted. The server cuts them to its limits and stores neither.
 */
public record ChatTurn(String question, String answer) {

    /** The class name only, because a text of a turn may not reach a log. */
    @Override
    public String toString() {
        return "ChatTurn";
    }
}
