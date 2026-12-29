package io.devflow.gitci.api;

import java.util.UUID;

/**
 * An HTTP 202 response contains the failure identifier and pending status. An HTTP 200 replay includes
 * the committed cluster and match metadata, with a null similarity for hash matches and seeds.
 *
 * <pre>{@code
 * {"failureId":"b12da86d-ea42-4bbf-85f7-dbc604149d07","status":"ASSIGNED",
 *  "clusterId":"a11dac88-6c45-41eb-97df-741a2ebb93ca","method":"STACK_HASH","similarity":null}
 * }</pre>
 */
public record CiFailureClusterSubmission(
        UUID failureId, Status status, UUID clusterId, CiFailureMatchMethod method, Double similarity) {
    public enum Status { PENDING, ASSIGNED }
}
