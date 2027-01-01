# Design

Author: Tien Lam (@tienlam15)

## D1. Input

`CiAnalysisSources.evidence` reads the evidence of the run. The prompt holds the title and status of the task, one line per fact with its ID,
then log lines as far as `devflow.ai.chat.max-prompt-chars` allows. Facts that do not fit are counted in the prompt, and their IDs do not
count as known. All of it stands between boundary lines with a random ID, as in the other CI prompts.

The AI summary is not sent: it was made from the shorter excerpt. It is still stored and shown.

## D2. When the AI is not called

| Case | Result |
|---|---|
| Automatic run, evidence was read and there is none | `HANDOFF`, written by code, model `rules`, no unit of the daily limit |
| Evidence exists, summary is missing or only the fallback | The AI is called with the evidence |
| A person asks and there is no evidence, or it cannot be read | As before from the summary, but without the diff and as `HANDOFF` |
| Neither evidence nor summary | `FAILED`, as before |

A person may ask again about an old failure whose evidence has expired. Handing that over without a call would replace a useful text with an
empty one, so the earlier way stays.

A result of code is not shared with other runs of the group, because a later run may have evidence.

## D3. Answer

`level`, `cause`, `evidence` (IDs), `places` (IDs), `hypotheses` (at most 2: text, IDs, check), `steps` (0 to 8), `command`, `verify`,
`missing` (fixed values). Wrong shape or length: one more attempt, as today. A wrong claim lowers the level and is not asked again.

Places are IDs, so code fills in the path and line from the evidence. An invented path is not possible.

## D4. Level

1. The cause needs at least one ID, and all its IDs must be known. Otherwise `HANDOFF` with a text written by code.
2. `FIX` needs a command on the allowlist that stands word for word in the evidence sent, a way to verify, and no failed test, compiler error
   or dependency error in the run. Otherwise `LOCATE` is tried.
3. `LOCATE` needs at least one place from a known ID. Otherwise `HANDOFF`, which keeps the cause.

Hypotheses without a known ID or without a check are dropped. `HANDOFF` holds the first places of the evidence and, as steps, only the checks
of the hypotheses. The code of the first reason for a lower level is stored and counted in
`devflow.ai.ci_analysis.level{level,reason}`. Logs hold no content.

The command is only shown. DevFlow never runs it.

## D5. Stored data

The fields are added to the JSON in `ai_ci_analyses.content`. Rows without `level` are analyses from before, or from while the switch is off.
`confidence` stays because the current screen needs it: `MEDIUM` for `FIX`, otherwise `LOW`. It is set by code.

A version of the service from before this change cannot read the new fields. After a rollback such an analysis must be asked for again. Turning
the switch off does not have this effect.

## D6. Not done

- No diff, so the rule about analyses of another commit has nothing to hide yet. A shared analysis is marked as today.
- The quality of the answers is not known. Before the switch is turned on, both prompts must be compared on real failures, which costs AI calls.
