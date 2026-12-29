package io.devflow.split.contract.board;

import java.util.List;
import java.util.UUID;

/** Result of executing a Board operation through scoped split adapters (tasks.md 5.3, design.md §2). */
public record BoardActionOutcome(
        boolean succeeded,
        int httpStatus,
        String problemCode,
        UUID resourceId,
        long version,
        List<BoardTransactionPhase> observedPhases,
        boolean networkCallInsideWriteTx
) {
    public BoardActionOutcome {
        observedPhases = observedPhases == null ? List.of() : List.copyOf(observedPhases);
    }
}
