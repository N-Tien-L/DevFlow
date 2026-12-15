package io.devflow.gitci.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Repository-scoped page ordered by latest occurrence. Each cluster includes up to five related attempts.
 *
 * <pre>{@code
 * {"items":[{"clusterId":"a11dac88-6c45-41eb-97df-741a2ebb93ca","label":"ValueError","count":1,
 *  "latestAt":"2026-12-14T10:11:12Z","method":"SEED","similarity":null,"attempts":[
 *  {"failureId":"b12da86d-ea42-4bbf-85f7-dbc604149d07","runId":"31","runAttempt":1,
 *   "occurredAt":"2026-12-14T10:11:12Z","method":"SEED","similarity":null}]}],"hasNext":false}
 * }</pre>
 */
public record CiFailureClusterPage(List<Item> items, boolean hasNext) {
    public record Item(UUID clusterId, String label, long count, Instant latestAt, CiFailureMatchMethod method,
                       Double similarity, List<Attempt> attempts) {
    }

    public record Attempt(UUID failureId, String runId, int runAttempt, Instant occurredAt,
                          CiFailureMatchMethod method, Double similarity) {
    }
}
