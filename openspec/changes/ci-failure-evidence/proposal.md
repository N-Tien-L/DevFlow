# Proposal

Author: Tien Lam (@tienlam15)

## Why

DevFlow keeps about 20 lines of each failed log and hands a three-line AI summary to people and coding agents. The first compiler error,
the failed tests and their places are often cut away. In a replay of 565 public failures, the kept lines named at least one file of the
real fix in 40% of the cases; the full log did in 90% (`evidence.md`). When the AI is down there is no summary and an agent gets nothing.

This is the first step of the approved design for the work after CI routing. It needs no new GitHub permission and no AI call.

## What Changes

- While the full redacted log is in memory, fixed rules take the errors, failed tests and their places out of it. Only these facts are stored.
- `lookupTaskFailure` returns them after the summary, and also when no summary exists.
- One switch for both runners, off by default. With the switch off nothing is stored and the tool answers as before.

## Out of scope

The three levels of an answer, a new AI prompt, the diff of a pull request, source code, changes of the UI, and the routing of failures
(`ci-failure-routing`).

## Capabilities

### New Capabilities

- `ci-failure-evidence`: facts taken from the full log of a failed run, and who may read them.

### Modified Capabilities

- `mcp-server`: `lookupTaskFailure` adds the facts of the attempt.

## Impact

| Module | Change |
|---|---|
| `gitci` | Rules, one nullable column of `ci_failures`, one private read |
| `ai` | Text of the MCP tool |
| Split contracts | Private read `failure-evidence`, open to AI only |
