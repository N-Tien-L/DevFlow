package io.devflow.split.contract.board;

/** Observable execution phases verifying Auth preflight completes before Board write transactions open. */
public enum BoardTransactionPhase {
    PREFLIGHT_AUTH,
    LOCAL_TX_BEGIN,
    LOCAL_TX_COMMIT,
    LOCAL_TX_ROLLBACK
}
