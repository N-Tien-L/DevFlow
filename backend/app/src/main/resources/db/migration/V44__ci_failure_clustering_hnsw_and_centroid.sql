-- DevFlow T-080: Persistent running cluster centroids and partial HNSW index for CI failure clustering.
-- Extends gitci-owned ci_failure_clusters additively so centroids survive the 7-day log & member embedding purge.
-- Plain PostgreSQL, non-superuser roles without vector privilege, and custom schemas without `public` on search_path
-- remain fully supported.

ALTER TABLE ci_failure_clusters
    ADD COLUMN member_count INTEGER NOT NULL DEFAULT 0 CHECK (member_count >= 0),
    ADD COLUMN centroid_dimensions INTEGER CHECK (centroid_dimensions IS NULL OR (centroid_dimensions BETWEEN 1 AND 1536)),
    ADD COLUMN centroid_model_key VARCHAR(255),
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;

UPDATE ci_failure_clusters c
SET member_count = counts.cnt
FROM (
    SELECT cluster_id, COUNT(*)::INTEGER AS cnt
    FROM ci_failures
    WHERE cluster_id IS NOT NULL
    GROUP BY cluster_id
) counts
WHERE c.id = counts.cluster_id;

DO $migration$
DECLARE
    v_schema TEXT;
BEGIN
    SELECT tn.nspname
    INTO v_schema
    FROM pg_attribute a
    JOIN pg_class c ON c.oid = a.attrelid
    JOIN pg_namespace cn ON cn.oid = c.relnamespace
    JOIN pg_type t ON t.oid = a.atttypid
    JOIN pg_namespace tn ON tn.oid = t.typnamespace
    JOIN pg_extension e ON e.extnamespace = t.typnamespace AND e.extname = 'vector'
    WHERE cn.nspname = current_schema()
      AND c.relname = 'ci_failures'
      AND a.attname = 'embedding'
      AND NOT a.attisdropped
      AND t.typname = 'vector'
      AND a.atttypmod = 1536;

    IF v_schema IS NOT NULL THEN
        EXECUTE format($sql$
            ALTER TABLE ci_failure_clusters
                ADD COLUMN centroid %1$I.vector(1536),
                ADD COLUMN centroid_sum %1$I.vector(1536),
                ADD CONSTRAINT ck_failure_cluster_centroid CHECK (
                    (centroid IS NULL AND centroid_sum IS NULL AND centroid_dimensions IS NULL AND centroid_model_key IS NULL)
                    OR (centroid IS NOT NULL AND centroid_sum IS NOT NULL AND centroid_dimensions IS NOT NULL
                        AND centroid_model_key IS NOT NULL AND btrim(centroid_model_key) <> '' AND member_count >= 1)
                )
        $sql$, v_schema);

        EXECUTE format($sql$
            CREATE INDEX idx_failure_clusters_centroid_hnsw
                ON ci_failure_clusters USING hnsw (centroid %1$I.vector_cosine_ops)
                WHERE centroid IS NOT NULL
        $sql$, v_schema);
    ELSE
        ALTER TABLE ci_failure_clusters
            ADD CONSTRAINT ck_failure_cluster_centroid_no_vector CHECK (
                centroid_dimensions IS NULL AND centroid_model_key IS NULL
            );
    END IF;
END
$migration$;
