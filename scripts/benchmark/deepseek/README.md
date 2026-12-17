# Offline coding benchmark preflight

The default preflight is offline. Live dispatch is a separate, owner-controlled step. No prompt, model credentials, raw DB, generated source or
operator policy belongs in Git.

## Reproduce

Use Linux with bubblewrap, Git, Python 3.11+, GNU tar, flock, the original local
OpenCode database and snapshot store, the configured wrapper, Context Mode and
RTK plugins, JDK 21 and populated Gradle wrapper and dependency caches.
Run from this directory, serially.

```sh
python3 -B runner.py
python3 -B collect.py
# Substitute the directory printed by runner.py
python3 -B verify.py "$HOME/deepseek-opencode2-benchmark/dry-XXXXXXXX/A"
```

The first command reconstructs the user text via a read-only SQL projection.
It requires the original first assistant snapshot tree, the pristine Auth source
subtree and the pinned SHA-256 of the extracted file manifest. The manifest
includes paths, byte digests and owner executable bits. No linked worktree is
opened. The snapshot includes other lanes as they existed at the start of W1.
The original absolute path in the brief resolves to a private bind mount only
inside bubblewrap. Do not run the brief on the host.

The local probe rebuilds the relevant provider settings with a placeholder,
copies the read/edit/shell rules, global instructions and RTK hook, and enables
the Context Mode plugin and MCP server. It excludes unrelated providers, status
plugins and Context7. The global control uses declared limits. A and B override
the output ceiling to 32000 and set the context ceiling to 200000 and 1048576.
The local model endpoint verifies advertised limits and variants. This cannot
prove the sampling effort or completion limit sent to a remote server.

All probes run without external networking or inherited credentials. The
OpenCode DB must contain zero messages. A separate stdio check exercises
indexing, search and execution with synthetic text. These disposable homes are
never inputs to live runs. The source is read-only except for Auth src. The
private home and temporary files remain writable. An accelerated clock scales
180, 420, 720 and 900 seconds by 0.002. The test checks a denied write, recovers
a synthetic file and checks an inherited lock after killing the PID namespace.
The observations include file digests, not file bodies. This tests timeout
mechanics, not sustained performance or adversarial containment.

## Measurement and verification

The replay checks known W1 counts and independently sums token fields with SQL.
Only projected message metadata and tool parts are examined. Tool bodies are
processed in memory. File identities are hashed. Times are milliseconds from
the first message. TTFT is creation to first token, summarized by median,
nearest-rank p95 and max. Tool duration uses the union of run intervals.
The input total includes fresh, cached and cache-write tokens. Projected size
adds output, reasoning count and an approximate UTF-16 tool text estimate.
HTTP requests and retries remain unknown. Duplicate read ratio counts repeat
paths, including distinct ranges. Exact repeated inputs have a same_as index.
Post-compaction overlap counts UTF-8 bytes in normalized lines of at least 40
characters against the frozen pre-compaction set, following the historical
exclusions. None of these proxies measures correctness.

Verification checks the input manifest, rejects symlinks and out-of-scope
changes, and copies the result into a fresh sandbox. Only Gradle caches and the
wrapper distribution are seeded. The gate uses offline mode, no persistent
daemon and no build cache. Test counts come from fresh JUnit XML. A zero exit
with unchanged source is a control. Never promote a gate result to PASS without
reviewing the actual diff, new tests, retained assertions and OpenSpec 2.1–2.4.

## Live execution safeguards

Keep dispatch blocked until the route, scope, spend and data transfer have
explicit authorization and supported enforcement. The offline probe cannot
be converted into a worker by passing it a prompt. The live adapter must keep
credentials outside the tool sandbox, restrict egress and delegation, check
the actual model and effort, isolate fresh sessions and indexes, enforce the
one-use launch budget and avoid retaining private reasoning. Verify build
scratch space and cache parity in that adapter. Preserve source observations
and sanitized telemetry on interruption. Validate actual test and write times
against the diff and command outcomes. Record unavailable data as unknown.
Keep verification time separate. Pair AB, BA, AB and retain failures in all
denominators. Without a threshold crossing in A the compaction hypothesis
remains untested.

## Round 1 preflight

Run `python3 -B round_one.py` to compare the designated feature checkout to
the original snapshot. This reads Git without optional index writes and checks
all non-ignored paths, bytes and executable bits. It writes six NOT_STARTED
trial records to a new private directory under the benchmark root. These are
planning records only. They neither authorize a launch nor establish what
effort a provider received. Repeat the checkout check before each trial and
keep ignored handoff and history files out of the worker namespace.

## Guarded terminal adapter

Run `python3 -B trial.py --offline` to test the network namespace, private
socket and request validation with a synthetic client and fake upstream.
This test does not dispatch an agent. The ordinary preflight runner remains
offline. Live execution requires the owner-managed guard, exact checkout,
pinned harness, an unused grant for the specific trial and the previous
trial's verification record. A consumed grant cannot be retried. The global
metered setting remains unchanged. The provider budget is a shared monthly
limit, not a fresh allowance per experiment.

The host verifies the active buyer key and hard stop before opening inference.
Only the host gateway receives the key. The worker reaches a loopback relay in
a private network namespace. The gateway validates the model, high effort,
streaming mode and completion ceiling, supplies 32000 if the ceiling is absent,
and removes delegation tools from the advertised list. Its request records
count upstream calls and HTTP status codes. Unexpected requests or errors
close the gate. This is an additional control, not an adversarial security
boundary. The worker can see its own ephemeral runtime state.

Worker HOME, DB, Context Mode index and build scratch space are temporary.
Only source, execution metadata and sanitized measurements persist. The raw
session DB is discarded to avoid retaining model reasoning. Source changes
are sampled, so a change timestamp is an observation bound. Independently
verify every result, including interrupted runs. Freeze edits to harness
code after issuing plans since the grant binds the code digest.

## Gateway diagnostics for A3 and B3

The supervisor records the first gateway failure in `execution.json` as
`gateway_failure`. A null value means no exception was observed at capture
time. Inspect `gateway_stage_at_stop` for a request still active at timeout.
`gateway_attempts` counts local POST attempts. The upstream request count
remains the length of `requests`. An attempt is marked sent only once the
HTTP client returns from sending it. A send exception can occur after a
partial transmission. The HTTP status belongs to that attempt alone.

Stages distinguish local request validation (including model, effort and
output), upstream send and headers, HTTP status, SSE decoding, response model,
provider error events and writes to the local client. Failure details contain
only time, attempt number, stage, exception class, numeric errno if available,
send status and HTTP status. Do not log exception messages or payloads.
A stage identifies where the error surfaced and cannot establish provider
fault on its own. A1 and A2 lack these fields and remain unattributed.

From this directory run `python3 -B -m unittest discover -s tests` and
`python3 -B trial.py --offline` to exercise the diagnostics without inference.

## Preflight and the A3 replacement

The original A3 stopped during the provider budget lookup before any model
request. Keep its spent marker and failure record. The separately authorized
assignment A3R1 uses the same A3 measurement slot and input. It has its own
plan, expiring grant and spent marker. B3 requires the replacement's completion
and independent verification records.

Before contacting the provider, the runner checks the workspace, plan and
unspent grant without consuming it. It verifies the existing hard stop, then
revalidates and consumes the grant under the trial lock. A failed budget check
leaves the grant untouched and the original expiration unchanged. No automatic
retry occurs. A successful preflight consumes the grant before sandbox setup.
