# CI failure clustering

Open a task's Git & CI activity and expand the repository's failure groups. The most recent failure determines the method and displayed score. SEED starts a group. STACK_HASH indicates an exact normalized match. Only VECTOR supplies a measured cosine. The list counts unique failures, including previous attempts, and shows up to five recent runs per group.

## Operations

Back up a populated database and check collation compatibility before switching the PostgreSQL 17 image. Start the local database with `docker compose up -d db`, then start the application so Flyway provisions the schema. Check the capability directly.

```sh
docker compose exec db psql -U devflow -c '\dx' -c '\d ci_failures'
```

Expect vector and embedding vector(1536). Plain PostgreSQL and restricted hosts run hash-only. To upgrade such a host, provision the extension and add the nullable column through a new forward migration, then restart. Monitor `devflow.gitci.ci.cluster.vector.available`, queue age, created groups, fallback counts and terminal failures.

Automatic grouping needs READY logs. Configure GitHub Actions access first. Set CI_LOG_FETCH_ENABLED=true in Compose to enable fetching, publishing and retention together. If configured individually, also set CI_FAILURE_PUBLISH_ENABLED=true and CI_LOG_RETENTION_ENABLED=true. Pausing the publisher prevents pending log cleanup and can fill the admission backlog. Keep the default deterministic provider for offline processing. Only use AI_PROVIDER=openai with OPENAI_API_KEY if export of allow-listed signatures and frames to the configured OpenAI endpoint is authorized. Chat configuration remains independent. The embedding profile uses text-embedding-3-small, four concurrent calls per instance, up to 60 attempts per workspace per minute, one transient retry and a breaker. No key, unavailable vector search or provider failure selects local hashing. Configure CI_CLUSTERING_THRESHOLD in Compose (default 0.85). Set CI_CLUSTERING_ENABLED=false to pause processing while investigating. Retain the additive schema on rollback.

When using a gateway, set OPENAI_BASE_URL to its approved HTTPS base URL, including any required path prefix. Compose forwards this setting to the backend.

Disabling clustering also pauses its retention job. CI_CLUSTERING_RETENTION_ENABLED=false pauses only that job. Keep retention enabled during normal operation so expired vectors are cleared.

## API

Use a current member JWT. GET `/api/v1/gitci/failures/clusters?workspaceId=<uuid>&repositoryId=<uuid>&page=0&size=20` returns items and hasNext. POST `/api/v1/gitci/failures/cluster` accepts JSON containing workspaceId, repositoryId and failureId. Expect 202 for queued work or 200 for an existing assignment. Refresh after processing. Respect Retry-After on 429. A 409 can indicate expired evidence or exhausted processing. Inspect correlated worker outcomes without logging snippets or provider payloads.
