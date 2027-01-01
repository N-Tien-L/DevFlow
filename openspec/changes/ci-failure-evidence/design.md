# Design

## Context

- The monolith cuts the log in `CiLogSanitizer`. The split uses the same class for GitHub, but for local log files its worker keeps the
  first 16 KB. Both must give the same evidence.
- `ci-failure-routing` has no code yet and plans to read facts at the same place. It can use this extractor instead of a second pass.

## Decisions

### D1. One pure class, two callers

`CiEvidenceExtractor` takes redacted text and returns `CiFailureEvidence`. `CiLogSanitizer` calls it for each file before the cut. The split
worker calls it only for a local file. The worker cleans every stored string again with its own, slightly stricter rules.

### D2. Rules

| Source | Facts |
|---|---|
| javac | file, line, message |
| TypeScript | file, line, code, message |
| ESLint | file, line, rule, message |
| JUnit in Gradle | test, message, first place in project code |
| Vitest | test, message, file, line |
| Gradle and npm dependency errors | message |
| `path:line: message`, Python traceback | file, line, message |
| Anything else | the first and the last error line of the job |

All rules run on every log, so a wrong kind of failure can never hide evidence. The last row is used only when no rule of a named tool matched in
the job, and prefers lines that the tool itself marks as an error. Tools that DevFlow does not use get no rule of their own.

The redaction reads `TokenService.java:42` as a token with the value 42. The text for the rules is redacted by the same patterns, except that a
source file followed by a line number is not a secret. The stored excerpt does not change.

Paths of the runner become paths of the repository. Places in libraries are dropped. A Java stack trace has only the package path, which is
stored as it is.

Limits: 20 errors (of each file two before any third, when there are more), 20 tests, 400 characters per text, 6 KB of log lines around them, 16 KB in total, 1 second. Totals count what was cut.

### D3. A column, not a table

`ci_failures.evidence` is nullable text with JSON. It is deleted with the repository and workspace, and is cleared when the log expires. The
approved draft named a table; a column gives the same with no extra erasure path. A read also checks the expiry, as for the excerpt.

### D4. A failure never costs the log

An error or a timeout in the rules stores the log without evidence and is counted in `devflow.gitci.ci.evidence{outcome}`.

### D5. A separate read

`GitCiApi.findFailureEvidence(workspaceId, pipelineId)` and the private read `failure-evidence`. `failure-context` stays as it is, so services of
different versions still understand each other. If the read fails, the tool answers with the summary only.

### D6. Text for agents

Evidence comes from a log that anybody with a branch can write. Each value is put on one line, and the text says that it is data. The tool
also says that DevFlow did not read the diff or the source code.

## Risks

- [The rules miss a tool] -> first and last error lines remain.
- [Names of tests are kept longer than the log] -> no, they expire with it: 7 days in the monolith, 24 hours in the split.
- [Secret in an evidence line] -> rules only see redacted text, and the split cleans it a second time.

## Rollout

`DEVFLOW_GITCI_EVIDENCE_ENABLED=false` by default. Not turned on in the demo before the defence on 2027-01-04. Turning it off stops writing and
reading; old values expire.
