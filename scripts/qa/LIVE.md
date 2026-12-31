# DevFlow QA

For five-service E2E run `python3 scripts/qa/e2e_stack.py check` and follow
[P0 smoke](../../docs/e2e/P0_SMOKE_VI.md), [the full design](../../docs/reviews/E2E_FULL_TEST_DESIGN_2026-12-31_VI.md)
and [devflow-qa](../../.agents/skills/devflow-qa/SKILL.md). Use only the READY address.

## Legacy T-085 replay and lab fixtures only

Everything below is historical. Do not use the lab, live.py or run-all.sh for E2E.
Outbound messages require explicit permission.

Run commands from the trusted target checkout. Set QA to the absolute scripts/qa
directory in the checkout containing this skill. Use a local JDK 21 and Docker
Compose. Run `docker compose ls` and check ports before choosing a deployment.
On this workstation the main checkout is normally under ~/Projects/DevFlow.
Use --env-dir for another trusted directory containing ignored .env and
.env.testing files. Do not source either file or pass secrets in arguments.
Use the dedicated QA account, sandbox repository, channel and mailbox only.

## Choose checks by outcome

```bash
python3 "$QA/live.py" web
python3 "$QA/live.py" lab
python3 "$QA/live.py" oauth turnstile
python3 "$QA/live.py" github discord mail --sandbox OWNER/REPO
python3 "$QA/live.py" device --mobile-dir /path/to/DevFlow-mobile --expo-apk /path/to/trusted-go.apk
```

Combine independent check names in one call. Each runs once. Errors leave the
other checks runnable. Read the private summary.json under the printed directory.
A nonzero exit means at least one requested check failed or was blocked.
The checkout SHA does not identify a running deployment or mobile build.
Record these separately. Keep the deployment and live test evidence out of Git.

* web uses Chromium against devflow.localhost port 8443, visits /account
  anonymously and verifies redirection and login fields. lab builds a committed
  HEAD, seeds an isolated stack on 28443, reads the fixture owner from Postgres,
  signs in through the UI, checks the account email after navigation, then removes
  the lab. Local TLS exceptions are only for the loopback fixture host.
  Both use the local Playwright installation under
  ~/.local/state/devflow-lan-smoke/playwright/node_modules. For a fresh install
  use a private npm directory, install playwright and its Chromium binary,
  then set QA_NODE_MODULES to that directory's node_modules.
* oauth and turnstile use the disposable Auth HTTP test fixture described below.
  Use --existing-lan only to select the older private OAuth launcher.
* github reads the sandbox Actions list, discord reads webhook metadata, mail
  authenticates to Brevo over STARTTLS and opens Gmail IMAP read-only. These
  checks send no messages. The GitHub sandbox slug is in B-05 of the report.
  For actual delivery follow [Group B](README.md#historical-sources-and-live-group-b).
  Use a unique task marker and correlate its workflow run, provider delivery,
  stored notification and visible web/mobile items. Verify one item after
  redelivery. For email match only the test recipient and run window, open
  only the approved app origin, then test link consumption and reuse.
* device boots a disposable read-only DevFlow_QA AVD on emulator-5580 using
  ANDROID_HOME or ~/Android/Sdk. Without flags it checks the installed native
  package reaches foreground. For Expo install dependencies in a separate
  mobile checkout first. The runner can install a supplied trusted Expo Go APK
  into the disposable session. It starts localhost Metro on 18091 and checks
  both login inputs. It stops Metro and the emulator. For authenticated flows
  keep a dedicated session open instead, route the test API through adb reverse
  to the scoped local proxy, verify login and follow B-06 and B-09. Never expose
  the API or WebSocket relay through a public tunnel.

## Complete the requested scenario

For a multi-step feature use [setup-lab and cleanup](README.md#disposable-p1-lab)
instead of the short-lived lab check. Record the exact lab path immediately.
Use the fixture credentials inside that lab only. Choose owner, member and
outsider based on the access rule. Drive the feature through the browser and
verify the other actor's view. Query only the matching test entity through
the project's postgres service. Filter service logs by test timestamp and
correlation ID. Report counts and error codes, never full payloads or links.
For an external write confirm the existing authorization covers the recipient,
action and sandbox. Use historical templates as references, never blindly replay
old scripts against a shared deployment.

Create a private report.md beside summary.json with UTC time, commits, deployment,
actor role, steps, expected/observed outcome, evidence counts, verdict and
remaining gaps. Mark checks PASS, FAIL, BLOCKED or NOT RUN. Record provider
access and actual delivery separately. Remove only this run's data, hooks,
temporary tokens, tunnels, reverse rules, emulator and lab. If interrupted,
check the printed lab path and use cleanup.sh on that exact directory. Verify
the named project is gone. Retain sanitized evidence and disclose leftovers.

## Authentication with real providers

Use JDK 21, Docker for Testcontainers, Python requests, npm, Playwright Chromium
and Orca. Run from a trusted committed revision. The runner edits only a private
archive of the Auth integration fixture. It removes stub endpoint overrides,
builds the split frontend, starts Auth and Gateway with fresh PostgreSQL and
Redis on random ports, and destroys the temporary files after the test.
The fixture uses test data for board reads. No second Compose stack is needed.

* oauth uses the registered HTTPS origin from the private LAN stack.env, or
  --oauth-origin https://HOST. Use the dedicated Playwright test profile.
  The QA browser maps only this callback host to loopback port 28443 and pins
  the ephemeral certificate key. GitHub still uses normal public TLS.
  The fixture binds the GitHub identity returned by the sandbox token's /user
  endpoint. Use --sandbox TEST_HANDLE/REPO to specify the login instead.
  The callback, exchange, linked handle, logout and redirect must all pass.
  If GitHub asks for login, consent or MFA, complete it in the dedicated profile.
* turnstile uses the real staging site key and matching server secret from the
  QA env directory. Allow localhost in the test widget. Missing and invalid
  tokens must return 400 BOT_CHALLENGE_FAILED. Orca opens the built app on
  localhost:39120 and submits the fixture form only after the widget is ready.
  Complete any interactive challenge in that tab. Success requires both login
  and the fixture workspace via the API. No token values belong in reports.

The temporary Java harnesses depend on the checked-out test source layout.
Check fixture setup errors after refactors. Never run them in the main checkout
by manually editing application files. Run the tooling tests from repo root
with `python3 -m unittest discover -s scripts/qa`.

## Notification delivery

Both commands below send real test alerts. Check the authorized sandbox and
recipients first. Never use production credentials or a shared user profile.

```bash
python3 "$QA/live.py" notifications --receivers-only --send-test
python3 "$QA/live.py" notifications --send-test --sandbox OWNER/REPO --run-id ID \
  --mobile-dir /path/to/DevFlow-mobile --expo-apk /path/to/trusted-go.apk
```

**Receiver scope** uses the Notification service integration fixtures and a
fresh PostgreSQL database for each worker. It supplies synthetic CI events,
real Discord and Brevo destinations, and reads only new sender-matched messages
from the test Gmail inbox. Expect a SENT chat delivery, SENT email outbox and
a message matching the generated task ID and CI category. The test links
point to a fixture. Discord SENT is provider acceptance only. This mode
does not test GitHub ingestion, Gemini, clients or the scheduled daily digest.

**Split scope** needs an idle Compose slot and a failed sandbox Actions run
with retained logs and a commit message mentioning the generated task key
(see B-05). The runner reads the GitHub run and signs local ping, push and
workflow events for a disposable repository binding. It repeats the completed
delivery ID to check deduplication. No public tunnel is opened. This is a
replay, not proof of a new GitHub-originated webhook. Verify READY logs,
one live Gemini summary matching the inbox, a single Discord delivery,
the web bell before and after reload, and the task-specific alert in Gmail.
With --mobile-dir, the Expo QA emulator also checks the inbox text and
requires one CI card. Without it Android is NOT RUN. For a fresh external
webhook, Discord UI, digest or reconnect test, follow the additional Group B
steps in README.md and record them separately.

For both scopes require TEST_EMAIL and TEST_EMAIL_ADDRESS to match the same
test Gmail inbox. Check mail, discord, github and ai profiles with preflight.py.
Use the ordinary local JDK and a recent Compose v2. Evidence records the scope
and per-step results. A blocked split run cannot be closed by a receiver pass.

## Reference run on 2026-12-28

The following observations apply to the integration environment, not production.
Auth and Gateway passed GitHub callback, exchange, linked account, logout and
protected redirect. Cloudflare rejected absent and invalid challenges and
accepted a real widget login that returned the user's workspace.

After #181, the split lab replayed the B-05 sandbox run twice with the same
delivery ID. The final clean run on the #182 code through c9d46ff0 observed
READY log retrieval, COMPLETE AI work, LLM source, one CI item and matching
text in Chromium before and after reload. The Discord and SMTP workers each
reported SENT with one attempt. Gmail contained the matching task link.
An earlier fresh run ended at a generic assertion with insufficient evidence
to attribute the failure. The runner now polls for enrichment and records
the individual states rather than assuming completion after five seconds.

Mobile commit a73cba4 reproduced B-06 with two CI cards. An isolated copy
with [the proposed mobile patch](../../docs/reviews/2026-12-28-t085/mobile-fixes.patch)
showed one CI card, count 1 and matching summary on the same lab. The clean
rerun also passed with the patched copy. This does not establish that the
mobile repository has integrated the patch. B-09, daily digest, Discord UI
and a new externally delivered webhook were outside this run.
