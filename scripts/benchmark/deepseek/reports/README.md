# Offline report export

Run `python3 -B reports/export.py` from the parent directory after independent
verification. It reads the private round1 folder, validates runtime identity
and rechecks timeline arithmetic in SQLite. Trials without a verification
record are pending and are omitted from the preview only. Check the exported
count against the six planned slots before reporting Round 1.

The standalone dashboard works from a file URL with scripts enabled. Pair
filters and the trial selector are local. The export contains no prompts,
assistant text, code diffs, raw tool output, provider headers or private
reasoning. Paths in the read histogram are represented by SHA-256 digests.
Keep the results private. The CSV uses milliseconds for fields ending in
`_ms` and seconds for other times. Empty cells represent missing observations.

Build timestamps are evidence from tool outputs containing Gradle and a
success or failure marker. Compilation alone can set first_successful_build.
Only a confirmed worker gate sets first_green. The separate verification
result applies to the copy at termination. Time to first write uses the first
filesystem observation, not a tool announcement. Tokens to first write
include metered turns starting before the observation, a proxy since message
and filesystem clocks have different origins. Consecutive successful tool
calls after an error do not necessarily resolve the cause of that error.
