# Remaining limitations of the split stack

What the five-service stack (T-085) does not do, does differently from the monolith, or needs an operator for.
It comes from comparing the 39 main specs with the code of the split stack on 28 December 2026
(task 14.9), and from the reviews of each slice. The route matrix is in Appendix D of
`openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md`.

## 1. Closed

| What | Why | What the user sees |
|---|---|---|
| MCP | Closed until `MCP_APPROVED_USERS` names accounts | 401, as for an unknown token |

## 2. Needs configuration or an outside account

| What | Without it |
|---|---|
| AI provider key | Fixed offline answers; a board draft says so in its text |
| GitHub OAuth app | No sign-in or link with GitHub |
| GitHub token for logs (`DEVFLOW_GITHUB_LOGS`) and a repository with a failed workflow | No download of real GitHub logs. The local CI memory demo can read fixture logs from disk |
| GitHub App (`DEVFLOW_GITHUB_APP`), and a line in its file for each repository | The pull request tab answers "not configured". With an App, details have 2 s in the split and 8 s in the monolith, so a slow GitHub shows an error instead of partial details |
| SMTP server (`DEVFLOW_SMTP`) | Mail goes to the local Mailpit |
| Chat webhooks (`DEVFLOW_CHAT_WEBHOOKS`) | The form shows, saving answers 503 |

## 3. Different from the monolith

**Outages**

- A request has one deadline. If another service does not decide in time, the answer is 503 and nothing is written.
  There is no fallback to an older decision: access decisions live at most 2 s.
- While Auth is down, nobody can do anything that needs a new decision. A pull request webhook is still accepted,
  without the name of the person who sent it. The log says so, but no metric counts it.
- While Board is down, a push or pull request webhook that names a task answers 503. GitHub does not send it again by
  itself; use "Redeliver" in the webhook settings.
- If Board or Auth stays down for more than about 15 s, events that need it go to quarantine. An operator replays them
  with `scripts/split/replay.sh`, AI events per task and in order.
- While Board is down, the audit log and its export answer 503 instead of a partial list. The filter for workspace
  administration still works.
- If GitCI or AI cannot remove its references to a deleted card in five attempts, they stay there until an operator
  replays the event. The card itself is gone from the board. No alert fires; Grafana shows the quarantined event.
- An AI task summary answers 503 when Auth cannot give the authors' names. The monolith uses a general label.

**Limits**

- Exports run one at a time for the whole Board service, one per user and 12 per minute. A board with more than about
  36 MB of text is refused with 413.
- An AI question about a project with more than 2,000 active tasks answers 503, and "Ask the project" answers 409.
- AI features allow 10 requests per user in 10 minutes, as in the monolith. Opening a task uses none; the
  v1.0.0 workflow starts analysis with a click. On develop, task-linked runs can also start analysis automatically
  when `DEVFLOW_AI_AUTO_ANALYSIS_ENABLED=true`. The demo enables it with `DEVFLOW_CI_MEMORY=true` unless overridden.
- A bulk edit of 50 cards with two automation rules takes 0.6 to 1.2 s, whatever the size of the columns. A rule that
  moves each card on into a column of 900 makes it 1.3 to 1.5 s. The first one after a start is the slowest. On a
  machine with a full CPU it can pass the 2 s budget and answer 503, with nothing written. Try again.
- Deleting a board with 2,000 cards and files takes about 0.9 s. A much larger board can pass the 2 s budget and
  answer 503, with nothing deleted.
- At most four reads of the audit log run at once in the whole Auth service, and two per user, counting exports and
  pages beyond the ninth that show Board events. Another one can answer 503; try again.
- While GitCI removes the links of a large deleted board, the webhooks of that workspace wait for it, at most 2 s. With
  about a million stored commits this can take longer. Those webhooks then answer 503; use "Redeliver".
- A Git event does not move a card into a column that already has 1,000 cards. The monolith tries again for a while; the
  split records `SKIPPED_TARGET_FULL` at once, so the next event of the card is not held up.
- A GitHub sign-in that takes more than 10 s ends with an error in JSON instead of the sign-in page.

**Behaviour**

- The audit log reads Board and Auth one after the other, not in one snapshot. An event that is recorded during those
  moments can be missing from a page and appear after a refresh.
- Deleting a task or a board is final in Board at once. GitCI and AI remove their links, flags and completion figures a
  moment later, or after they start again. The monolith does it in one transaction.
- Deleting a workspace answers 202 instead of 204. Access ends at once and the deletion cannot be stopped. The other
  services erase their rows and files a moment later, and once more at least three minutes after that, for a request
  that was still running. A stopped service follows after its restart. The 90-day receipt appears when all four are done.
  A file that was uploaded in the last minutes stays until its upload link has expired. On the demo stack everything was
  gone after about 7 minutes, with GitCI stopped at first and Auth restarted in between.
- Deleting an account answers 202 as well. All sessions and tokens end at once. Until Board and Notification have
  followed, comments and history show no name instead of "Deleted user", and cards stay assigned to the account.
- A Git event that was waiting when its task was deleted is still delivered, and Board ignores it.
- As in the monolith, a member who has a board open when somebody deletes it moves to another board. The notice about
  the deletion stays there until the member closes it or opens another board.
- As in the monolith, a repository connection or a default board can name a deleted board. The connection then shows the ID
  of the board, and the web UI has no action to move or disconnect it. For the default board, choose another one.
- A revoked session is refused on every protected request at once, not only on sensitive ones.
- Failed CI runs are grouped by their stack hash only, without embeddings.
- A comment that is deleted before delivery alerts nobody, because events carry identifiers and no text.
- Board shows names of active members only. A former member appears as `User <id>` in exports.
- An uncertain, possibly paid AI call is not repeated by itself. An operator decides with
  `demo.sh ci-summaries list` and `resolve`.
- `BOARD_GIT_AUTO_TRANSITION_ENABLED` and the monolith setting that turns the chat webhook host list off have no effect.
- When a database or another service is busy, Board's 503 and the gateway's own session check carry no `Retry-After`.

## 4. When a service stops

Measured on the demo stack on 28 December 2026. One service at a time was stopped for a few seconds and started again.
No request took longer than 2 s to fail, and none answered 500.

| Stopped | Answers 503 | Still works | Usable again after |
|---|---|---|---|
| AI | AI features | Everything else | 1 s |
| Notification | Inbox. A comment made meanwhile arrived in the inbox after the restart | Everything else | 5 s |
| GitCI | Git activity of a card | Everything else | 3 s |
| Board | Boards, cards, AI questions and webhooks that name a task | Account, members, inbox, Git activity | 9 s |
| Auth | Everything that needs an access decision | A pull request webhook is accepted | 8 s |
| RabbitMQ | Nothing. A comment made meanwhile reached the inbox after the restart | Everything | At once |
| Redis | Everything that needs an access decision | Not checked | 1 s |
| PostgreSQL | Everything that needs an access decision | Not checked | 3 s |

Longer stops, simultaneous outages and object storage were outside this measurement.

To repeat the Notification case, use only your own isolated [local demo](../scripts/split/README.md) with the default
project name and local delivery. Open the inbox and a board in separate sessions. Confirm that mentioning the inbox
user in a comment normally creates a notification. Stop only the Notification container.

```bash
id=$(docker ps -q --filter label=com.docker.compose.project=devflow-demo --filter label=com.docker.compose.service=notification)
docker stop "$id"
```

In the browser network panel, record the status and duration of `GET /api/v1/notifications` (expect 503).
Post another mention, check that the comment succeeds and restart promptly in the same shell.

```bash
docker start "$id"
```

Time from restart to the first successful inbox refresh and check for the queued notification. Record the polling
interval alongside recovery time. The table reports one local exercise and sets no availability guarantee.

## 5. Operations

- Attachments live in one bucket. Only the backup of a public host (`scripts/split/hosted.sh`) contains it, the one of the demo
  does not. All attachment routes answer 503 while storage is down.
- A download link stays valid for up to 300 s after the reader loses access.
- After a webhook secret is rotated, the old one stays valid for 24 hours. The key that encrypts the secrets cannot be
  rotated.
- Start Notification before AI when upgrading, so that a new event type has a consumer. Start GitCI and AI before Board
  for the same reason. Start GitCI before Auth, because Auth asks GitCI to erase accounts too. An older GitCI refuses that,
  and Auth asks again until the new one runs. Until then the erasure stays open.
- GitCI and AI keep the ID of every deleted task without a time limit, because an operator can replay an old event.
  For the same reason Board, GitCI, AI and Notification keep the ID of every deleted workspace, and nothing else of it.
- An erasure that a service does not confirm is tried again without end, at least every 5 minutes. No alert fires.
  `devflow_split_erasure_jobs_open` and `devflow_split_erasure_jobs_oldest_age_seconds` of Auth show it, and the log of
  Auth names the service.
- No switch closes only the deletion of workspaces and accounts. Before you go back to a version that does not know it,
  stop the gateway, which takes the whole app offline, and wait until no erasure is open (query in
  `scripts/split/README.md`). If you cannot wait, an open erasure is not lost, but it does not run either: the data stays
  until the newer version is back. An older version would also store an old event of a deleted workspace again if an
  operator replays one, and nothing would delete it.
- All services share one key for their private calls. Whoever holds it can pretend to be Auth and ask a service to erase a
  workspace or account, but a service first asks Auth and refuses while Auth still has it.
- A backup made before a deletion still holds the workspace or account. After a restore, delete it again.

**Personal data that stays after an account is deleted**

- A text about a solved CI failure stays in its workspace without its author and approver. If somebody typed a name into it,
  the name stays too. The hint below the field asks to leave names out.
- GitCI keeps the author names and email addresses that Git commits carry, as the monolith does.
- AI keeps a deadline-risk flag with the ID of the user until its purge, four days after the due date, as the monolith does.
- Stored events of workspaces that go on keep the IDs of the users they concern, without a name or an address. Board and
  AI never purge the events they sent. No service purges an event that it had to set aside (quarantine), even after a
  replay. Auth neither sends nor receives events.
- GitCI deletes Git and CI failure events 7 days after they were sent. It never purges its queue of failed CI tasks, which
  names no user.
- GitCI keeps the GitHub account ID of whoever opened or merged a pull request on a linked card in its event until 7 days
  after the event was sent, and without a limit if it could not be sent. That number leads to the public GitHub profile.
- A saved board filter for cards of the deleted user keeps their ID, as in the monolith. Without it the filter would show
  more cards than its owner chose. It now finds none, and the ID has no name any more.
- Auth keeps the ID, the time and a shortened IP address of the deletion, as the monolith does.
- No open-source MinIO release fixes CVE-2026-40344 and CVE-2026-41145, which let anybody who has seen one signed URL
  write any object. MinIO's port is not published. The web proxy drops the headers that such a request needs, and its
  storage port is bound to this host only. On a public host the files have their own name on port 443, behind the same rules.
- Prometheus and Grafana run only with `DEVFLOW_METRICS=true`, keep 24 hours or 256 MB, and have no alert rules.
  No meter counts busy-database answers. None shows how many events of Board or AI wait for the broker, or for how long.
  GitCI has both for Git events and CI failures, but not for its queue of failed CI tasks (`split_ci_task_failed_intents`).
- The stack was tested on one machine. There is no staging deployment and no test with the mobile app yet. The steps for a public
  host are in `docs/DEPLOY_SPLIT.md`. They were rehearsed with a local certificate, not on a server or through a real tunnel.
