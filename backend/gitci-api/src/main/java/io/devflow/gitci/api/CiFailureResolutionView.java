package io.devflow.gitci.api;

import java.util.List;

/**
 * What one failure shows: its own text, and at most three approved texts of other failures in its group.
 *
 * <pre>{@code
 * {"enabled":true,"grouped":true,"canApprove":false,"own":null,"similar":[
 *  {"failureId":"b12da86d-ea42-4bbf-85f7-dbc604149d07","summary":"Set Java 21 in setup-java.","status":"APPROVED",
 *   "version":1,"confirmedBy":"0d3f6a5e-0d2c-4c57-9d0c-6a4a2f1c9f11","confirmedAt":"2026-12-27T10:11:12Z",
 *   "approvedBy":null,"approvedAt":"2026-12-27T11:00:00Z",
 *   "source":{"repositoryName":"org/api","runId":"5001","runAttempt":1,
 *    "commitSha":"a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4a1b2c3d4",
 *    "url":"https://github.com/org/api/actions/runs/5001/attempts/1","occurredAt":"2026-12-27T10:00:00Z",
 *    "taskId":null}}]}
 * }</pre>
 */
public record CiFailureResolutionView(boolean enabled, boolean grouped, boolean canApprove, CiFailureResolution own,
                                      List<CiFailureResolution> similar) {
    public static CiFailureResolutionView disabled() {
        return new CiFailureResolutionView(false, false, false, null, List.of());
    }
}
