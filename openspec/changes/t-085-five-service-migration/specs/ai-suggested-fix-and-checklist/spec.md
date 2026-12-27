## MODIFIED Requirements

### Requirement: Rate limiting, client timeout and provider failures map to stable ProblemDetail codes

Both endpoints SHALL enforce the shared per-user AI rate limit (`429 AI_RATE_LIMITED` + `Retry-After`) and map provider
outages and invalid output to `503 AI_PROVIDER_UNAVAILABLE` (+ `Retry-After`) and `502 AI_OUTPUT_INVALID`. The SPA
SHALL apply a 65-second per-call timeout only to AI calls without changing the global 10-second timeout, so that it does
not give up before the 60-second deadline of the split gateway. No response or log SHALL expose prompts, keys, CI logs, or provider bodies.

#### Scenario: Per-user AI budget exhausted

- **WHEN** the caller has consumed the AI budget and calls either endpoint
- **THEN** the API returns HTTP 429 `AI_RATE_LIMITED` with `Retry-After`, makes no model call, and the modal tells the
  user how long to wait

#### Scenario: Provider times out, circuit is open, or client request times out

- **WHEN** the model provider exceeds its deadline, the circuit breaker is open, or the 65-second client timeout fires
  (status 0)
- **THEN** the server returns HTTP 503 `AI_PROVIDER_UNAVAILABLE` with `Retry-After` (or the client maps status 0) and
  the modal shows a retryable error without unmounting the task modal

#### Scenario: Failure body leaks nothing internal

- **WHEN** any of these failures is returned
- **THEN** the `ProblemDetail` carries only a stable `code`, a fixed message, the request path, a correlation id and a
  timestamp, and no exception type, stack trace, prompt fragment, key or CI log content
