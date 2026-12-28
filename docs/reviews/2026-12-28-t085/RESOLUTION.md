# Resolution of the T-085 review (#151–#179)

Written on 28 December 2026. It answers the review in [README.md](README.md) (merged with #180;
read at commit `490b0041`). That file and its data are the baseline and were not changed.

- Checked against `develop` at `f5c2b5b5` (#179), the main specs and the T-085 change.
- Fixed on `fix/T-085-review-findings`. The commits below are those of the branch; the merge squashes them.
- Every regression test of the review was first run on unmodified `f5c2b5b5`: 22 tests, 10 failed, the same ones as in the review.

## Verdicts

| ID | Verdict | Commit | Regression tests |
|---|---|---|---|
| H1 | Confirmed, fixed | `cbfb091c`, `1131a273` | `aRefusedConfirmCannotChangeTheConfirmedFile`, `aCopyThatOutlivesTheRequestLeavesNothingBehind`, `aConfirmWhoseCopyIsBeingDeletedCanBeRepeated` |
| H2 | Confirmed, fixed | `f7d01e28` | `ChatWebhookRoutesIntegrationTest` (through the real admin request), `ChatWebhookDeliveryIntegrationTest` |
| H3, other platform | Confirmed, fixed | `f7d01e28` | same classes |
| H3, new URL on the same platform | **Needs a product decision** | none | the current behaviour is pinned by a test |
| M1 | Confirmed, fixed | `f7d01e28` | `ChatWebhookDeliveryIntegrationTest` |
| M2 | Confirmed, fixed | `f7d01e28` | `twoEventsAtOnceKeepTheLimitOfWaitingMessages` |
| L1 | False positive | `0e47c8ce` (test only) | `aClientWithoutTheHeartbeatHeaderStaysOnlyWhileItIsHeard` |
| A-01 | Already fixed by #174; a remaining part fixed | `bd1e2ba6` | `takes a 404 %s for a deleted task` |
| A-02 | False positive (follows the T-085 spec) | none | none |
| A-03, P1-02 | Confirmed, made cheaper; a limit remains | `ee4a1eff` | `theLargestBulkEditWithRulesFitsTheBudget`, `aBulkEditThatIsRefusedAtItsEndWritesNothing` |
| P1-01 | Already fixed by #178 | none | `aGitMoveGoesToTheEndOfItsColumnAndReachesTheReports` |
| P1-03 | False positive (by design) | none | existing |
| R1 | Confirmed, fixed | `140fa6c9`, `97161d8d` | `schedulesThatKeepFailingDoNotHideALaterOne` (99, 100, 101, 250), `schedulesThatWerePutOffComeBeforeThoseThatBecameDueSince` |
| R2 | Confirmed, fixed | `5dbad4be`, `8d09818c` | `aFrameWhoseReaderIsBeingCheckedDoesNotEnterTheAnswerThatReplacesIt` (CHUNK, END, ERROR), `aCancelledAnswerEndsOnceAndBeforeTheNextOneBegins` |
| R3 | Confirmed, fixed | `c25baa27` | `theWaitThatGitHubAsksForBeginsWithItsAnswer`, `GitHubActionsReadClientTest` |
| F1 | Confirmed, fixed | `aaaaee30` | `aGitMoveTakesTheLastPlaceOfAColumnButNoMore`, `twoGitMovesAtOnceShareTheLastPlace` |
| F2 | Confirmed, fixed | `ad50762a` | the whole suite with and without `VITE_SPLIT_STACK=true` |
| F3 | Confirmed, fixed | `fd48c867` | `test_a_shared_report_does_not_stand_in_for_the_tests_of_a_module` |
| F4 | Accepted limitation | none | none |
| F5 | Confirmed (low), fixed | `07f1ebc6` | the existing gauge test in `AiCiSummaryProviderIntegrationTest`; no new test |
| B-03, B-06, B-09 | Confirmed, fixed on a local clone, **not delivered** | [mobile-fixes.patch](mobile-fixes.patch) | in the patch |
| B-01, B-02, B-04, B-05, B-07, B-08 | Observations without a defect | none | not repeated here: they need devices or real providers |
| O1 | **Needs the project owner** | none | none |
| O2 | Accepted limitation | none | none |

## Reasons and evidence

**H1.** Two confirms copied to one key, so the one that was refused could still replace the confirmed bytes. Now each confirm
copies to its own key. That key is written to the deletion outbox before the copy starts and taken out in the transaction that
makes the row ready. No database lock is held during the copy. Rows confirmed earlier keep their key.

**H2, M1, M2.** The spec says that disabling cancels what is waiting. A claimed message that had not left was missed. The limit of
500 and the age of 24 hours had gaps for two events at once and for a message whose worker had died.

**H3.** The review treats both cases alike. They differ. A message rendered for Slack is wrong for Discord, so a change of platform now
cancels the queue. For the same platform, the T-063 design calls a pasted URL a rotation of the secret, and then the queue should
survive. The server cannot tell a new secret from a new channel. The spec is silent, so the behaviour was not changed.

**L1.** STOMP 1.2 reads a missing `heart-beat` header as `0,0`, and nothing forbids such a client to send keepalives. The code
comment says so. A silent one is closed by the timeout, which a test now shows. The review found no way around the session check.

**A-01.** #174 hides the buttons. A stale page or another build could still get 404 `ROUTE_CLOSED` and drop a task that exists.

**A-02.** The T-085 spec requires that a revoked session is refused at once on every protected request.

**A-03, P1-02.** The refusal comes from the 2 s life of an access decision, which must not be extended. A refused edit writes nothing;
a test now forces that case and compares the state. The cost was 1,676 statements and a growing dirty check on every flush. Reading
the rules once per transaction and not flushing each log row gave, on the same machine and in three fresh JVMs each (one run of the
old code was lost because the Gradle daemon died):

| | Statements | First edit | Sixth edit |
|---|---:|---:|---:|
| Before | 1,676 | 1,124 and 1,173 ms | 616 and 609 ms |
| After | 1,480 | 980, 1,006 and 982 ms | 505, 506 and 501 ms |

This is a margin of about 15 percent, not a guarantee. It was not measured on a machine with a full CPU, where 503 stays possible.

**P1-03.** The design addresses chat frames to the user who asks, as the monolith does. Both tests of the review show that another user
gets nothing.

**R1.** Each poll began with the 100 oldest due schedules. 100 that fail hid all others for good. A poll now goes on where the last
one stopped, and a round ends at the time it began, so newer schedules cannot push out those that were put off.

**R2.** The access check of the reader takes time. Meanwhile a new question could replace the answer, and the page took the old END for
the end of the new one. The stream is now asked again under the socket's lock right before a frame is queued. `8d09818c`
does the same for the closing frame of a stopped answer. That gap is microseconds wide and has no test of its own.

**R3.** The wait was added to the time of the claim. It now begins with the answer, and dates are rounded up.

**F1.** `SPLIT_STACK_LIMITATIONS.md` listed it as a known difference. It broke a limit that every other write keeps, so it was fixed.
A full column gives `SKIPPED_TARGET_FULL` (migration V69) instead of a retry, because a retry would hold up later events of the card.
The monolith still retries.

**F3.** The check compares the test classes in the sources with the reports. On the reports of a full run it raised no false alarm.

**F4.** The deadline-risk spec says that a capped scan starts again with the most urgent tasks.

**O1.** Whether the approval of #151 was given outside GitHub is not visible in the repository.

**O2.** The T-085 design and `SPLIT_STACK_LIMITATIONS.md` say that the bucket is not part of the backup.

**Mobile.** The patch applies to DevFlow-mobile at `a73cba4`. Type check, lint, 633 tests and an Android bundle export passed. It was not
run on a device or against a real backend. B-06 is solved on the client only: alerts and failure groups are shown in separate blocks. A true
merge needs `failureId`, or repository, run and attempt, in the notification response. The new block needs approval.

## The original tests of the review on the fixed code

The tests of the review and the tests of their classes that were run with them: 24, of which 19 pass. Two hunks were adapted to neighbouring changes. Five still fail, each for a reason that is not the defect:

| Test | Why it stays red |
|---|---|
| `reviewDisabledDuringReadThenReenabled` (H2) | It writes the old SQL of the application itself (`WHERE status='PENDING'`), so it never runs the fix. The new tests use the admin request |
| `reviewRotation` (H3) | It expects the outcome that is waiting for a product decision |
| `reviewQueueLimit` (M2) | It runs both transactions on one thread. The second now waits for the first, which cannot go on, until the lock timeout. The new test uses two threads |
| `reviewAbsentHeartbeat` (L1) | It expects a rejection that no requirement asks for |
| `gitMoveRespectsDefaultColumnCapacity` (F1) | The column and the card are right. It also expects no hint, but every accepted Git event refreshes the Git badge |

## Verification

- `./gradlew check`: 4,614 tests, 4 failed, 1 skipped (the opt-in load test). Three failures were app tests that built the old object
  key from the ID. The fourth counted its own database polling as an open transaction, a race that `f5c2b5b5` has too. Both were
  corrected, and every module touched since then was run again. In that run one gateway test failed to start because its port was taken; the
  gateway suite then passed.
- The first full CI run found two mistakes of this branch, both corrected: the stack check still expected the old number of Board
  migrations, and a new webhook test took its own open transaction for one of the application on a slow machine.
- Vitest 920 of 920 in both modes, lint and the split build passed.
- `scripts/ci` 15 of 15, `scripts/split` 118 of 118, `openspec validate --all --strict` 46 of 46.
- An independent review of the branch found nothing blocking and seven smaller points. Five were
  handled; the spec still does not say what a change of platform or URL does to the queue, which belongs to the H3 decision. The
  other two are below.

## What remains

- An upload that is pending while the version changes can leave one unused object in the bucket, if the old process died during its copy.
- In the monolith only, an event that is being queued at the moment of a platform change can still send one message in the old format.
- Decisions: H3 for a new URL on the same platform, O1, and the new mobile block of B-06.
- Not repeated here: devices, push, external OAuth, mail and paid AI providers.
