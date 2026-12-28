package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.exception.AuthProblemException;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import org.springframework.http.HttpStatus;

/** Where {@link WorkspaceAuditService} gets the Board rows of the combined audit log. */
public interface BoardAuditSource {

    /**
     * Returns one page of at most {@code query.limit()} rows, newest first.
     *
     * @throws AuditSourceUnavailableException Board gave no usable answer
     */
    WorkspaceAuditSlice read(WorkspaceAuditSliceQuery query);

    /**
     * Whether Board answers over the network. All its rows are then read before the transaction for the Auth rows
     * opens. In one process both sides share that transaction.
     */
    boolean remote();

    /** HTTP 503: without the Board rows the list would look complete and not be. */
    class AuditSourceUnavailableException extends AuthProblemException {
        public AuditSourceUnavailableException() {
            super(HttpStatus.SERVICE_UNAVAILABLE, "AUDIT_SOURCE_UNAVAILABLE",
                    "Board activity cannot be read right now. Workspace administration events are still available.");
        }
    }
}
