# Proposal

## Why

On-call developers cannot tell which failed runs share a cause. T-059 groups recurring failures even when a deployment has no embedding service.

## What Changes

- Group sanitized failures inside one workspace repository and show frequency, recency, match quality and related attempts.
- Support asynchronous automatic and explicit clustering, cosine matching with a configured embedding provider and deterministic trace hashing offline.
- Enable pgvector in local Compose and measure new groups and fallbacks.

## Capabilities

### New Capabilities

- `ci-failure-clustering` groups and lists recurring CI failures.

### Modified Capabilities

None. Existing task PR checks and AI summaries keep their contracts.

## Impact

GitCI owns persistence, workers and REST. AI supplies read-only embeddings. Common carries an identifier-only event. App adds configuration and a forward migration. Compose, integration fixtures and the React GitCI view change. No dependency on notification delivery.
