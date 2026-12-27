package io.devflow.split;

import io.devflow.board.api.BoardMutationMessage;

/** Receives the unchanged Board live-view hint after the owning transaction has committed. */
@FunctionalInterface
interface BoardMutationHintSink {
    void publish(BoardMutationMessage message);
}
