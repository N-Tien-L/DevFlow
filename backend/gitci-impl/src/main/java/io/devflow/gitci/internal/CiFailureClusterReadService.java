package io.devflow.gitci.internal;

import io.devflow.gitci.api.CiFailureClusterPage;
import io.devflow.gitci.api.CiFailureClusterPage.Attempt;
import io.devflow.gitci.api.CiFailureClusterPage.Item;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class CiFailureClusterReadService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    CiFailureClusterReadService(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        transactions = CiLogFetchWorker.ciTransactions(manager);
        transactions.setReadOnly(true);
    }

    CiFailureClusterPage list(UUID workspace, UUID repository, int page, int size) {
        return transactions.execute(status -> {
            CiLogFetchWorker.timeouts(jdbc);
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM repositories WHERE workspace_id=? AND id=?)
                    """, Boolean.class, workspace, repository))) throw GitCiReadException.repositoryNotFound();
            Map<UUID, Item> groups = new LinkedHashMap<>();
            jdbc.query("""
                    WITH members AS (
                        SELECT c.id AS cluster_id,f.id AS failure_id,p.pipeline_id AS run_id,p.run_attempt,
                               COALESCE(p.finished_at,f.created_at) AS occurred_at,f.match_method,f.similarity
                        FROM ci_failure_clusters c
                        JOIN ci_failures f ON f.cluster_id=c.id
                        JOIN ci_pipelines p ON f.pipeline_id=p.id AND p.repository_id=c.repository_id
                        JOIN repositories r ON r.id=p.repository_id
                        WHERE r.workspace_id=? AND r.id=?
                    ), ranked AS (
                        SELECT *,COUNT(*) OVER (PARTITION BY cluster_id) AS occurrences,
                            ROW_NUMBER() OVER (PARTITION BY cluster_id ORDER BY occurred_at DESC,failure_id) AS recency
                        FROM members
                    ), selected AS (
                        SELECT cluster_id FROM ranked WHERE recency=1
                        ORDER BY occurred_at DESC,cluster_id LIMIT ? OFFSET ?
                    )
                    SELECT ranked.*,CASE WHEN ranked.recency=1 AND f.log_status='READY'
                        AND f.log_expires_at>clock_timestamp() THEN f.raw_log_snippet END AS excerpt
                    FROM selected JOIN ranked USING (cluster_id)
                    JOIN ci_failures f ON f.id=ranked.failure_id
                    WHERE recency<=5
                    ORDER BY MAX(ranked.occurred_at) OVER (PARTITION BY ranked.cluster_id) DESC,
                        ranked.cluster_id,ranked.recency
                    """, rs -> {
                UUID id = rs.getObject("cluster_id", UUID.class);
                var occurred = rs.getTimestamp("occurred_at").toInstant();
                var method = CiFailureClusterStore.method(rs);
                var similarity = CiFailureClusterStore.score(rs);
                Item item = groups.get(id);
                if (item == null) {
                    var signature = CiClusterSignature.extract(rs.getString("excerpt"));
                    item = new Item(id, signature == null ? "CI failure" : signature.safeLabel(),
                            rs.getLong("occurrences"), occurred,
                            method, similarity, new ArrayList<>());
                    groups.put(id, item);
                }
                item.attempts().add(new Attempt(rs.getObject("failure_id", UUID.class), rs.getString("run_id"),
                        rs.getInt("run_attempt"), occurred, method, similarity));
            }, workspace, repository, size + 1, page * size);
            List<Item> items = groups.values().stream().limit(size)
                    .map(item -> new Item(item.clusterId(), item.label(), item.count(), item.latestAt(),
                            item.method(), item.similarity(), List.copyOf(item.attempts())))
                    .toList();
            return new CiFailureClusterPage(items, groups.size() > size);
        });
    }
}
