# Draft PR recovery

## Pause publication

For one repository, turn off Draft PRs in Repository Connections as a workspace OWNER
or ADMIN. To pause publication across the deployment, set `GITCI_DRAFT_PR_ENABLED=false`
and roll it out to every backend replica. Publication requires this switch, App
enablement and repository opt-in. The application rechecks access before each GitHub
write. A request GitHub has already received may still complete. Keep the App binding
and signer available for read-only reconciliation while investigating. For a full App
shutdown or manual cutover, follow the [GitHub App rollback procedure](GITHUB_REPOSITORY_ONBOARDING.md#cleanup-and-rollback).

## Recover an interrupted operation

1. Open the original task's Draft PR status as the original requester. The current
   browser session, active task, workspace membership and matching active App binding
   determine whether the operation is visible. A stored verified PR link remains
   available after the grant and reviewed patch expire while those access checks pass.
2. If a write lease is still live, wait for its result or expiry. Status checks can
   observe GitHub and record verified progress without issuing GitHub writes or
   claiming a write lease. Explicit resume uses the same operation and exact reviewed
   digest, with a current scoped user grant, matching base and unexpired review window
   for any further writes. Use the same-origin task UI to resume.
3. Follow the recorded result before taking further action.

   | State | Safe action |
   |---|---|
   | Definitive rejection or a failed preparatory read | Resolve the rejection or wait for the rate limit or outage to pass. Resume the same operation within the review window after DevFlow verifies the recorded progress. |
   | Interrupted branch creation | A verified match advances the stored operation to `REF_READY` and skips branch creation. If the ref is absent and resume is still authorized, DevFlow can retry the deterministic branch create. A different ref or commit requires investigation. |
   | PR creation outcome uncertain | Recheck status. DevFlow uses a repository-scoped App credential with Pull requests read after the write lease expires. It requires a single exact PR match, including repository, base branch, operation head and commit, draft state where required, and canonical URL. This check can complete after the review window expires. A missing match can leave a conflict. Keep it under investigation and avoid starting a duplicate PR. |
   | Tree or commit creation outcome uncertain, or conflicting remote state | Review the repository's branch and PR history with an authorized maintainer. An unprovable Git object write can remain unresolved. Use a fresh review only after the maintainer has resolved any duplicate or conflicting remote work. |
   | Verified success | Open the stored canonical PR link. Further confirmation calls return that verified result while access checks pass. |

The operation owns a unique branch named `devflow/draft-pr/<operation-id>`. DevFlow
creates refs using GitHub's create operation and never updates an existing ref or
force-pushes. Ambiguous PR creation is observation-only. GitHub cannot make the final
base check and PR creation atomic. If the base advances after dispatch, review the
resulting draft before merging. Any cleanup of a leftover branch or draft belongs to an
authorized repository maintainer after inspecting its current state. Background cleanup
only removes local expired data.

## Investigate the alert

`DraftPrOperationStuck` uses `devflow_gitci_draft_operation_oldest_stuck_seconds`, the
age from creation of the oldest unresolved operation with an expired lease or a pending
or reconciliation stage without a lease. The gauge is zero when no row qualifies and
reports an unavailable sample if the database query fails. It remains active while
publication is off. Check the internal database health and recent GitHub rejection or
outage status, then use the original requester's status flow to reconcile. An expired
unresolved operation can continue to contribute to the alert until verified completion
or retention cleanup. Record operation identifiers only in restricted audit records.
Metric labels and incident notes omit tokens, patch content, provider messages, titles
and task text.

Reviewed diff and patch content expire with the original review window. Confirmed
minimal outcome metadata is retained for 30 days from the terminal time, capped at the
original resume deadline for late verification. Unresolved metadata is retained for 30
days from the resume deadline. Status checks preserve the original retention horizon.
Account, workspace and task erasure can remove this data sooner.
