# Live E2E operating guide

Run commands from the trusted target checkout. Set QA to the absolute scripts/qa
directory in the checkout containing this skill. Use a local JDK 21 and Docker
Compose. Run `docker compose ls` and check ports before choosing a deployment.
On this workstation the main checkout is normally under ~/Projects/DevFlow.
Use --env-dir for another trusted directory containing ignored .env and
.devflow-oauth.env files. Do not source either file or pass secrets in arguments.
Use the dedicated QA account, sandbox repository, channel and mailbox only.

## Choose checks by outcome

```bash
python3 "$QA/live.py" web
python3 "$QA/live.py" lab
python3 "$QA/live.py" oauth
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
* oauth invokes the installed private devflow-local GitHub smoke launcher using
  its dedicated profile, registered LAN callback and default account directory.
  Check the configured LAN origin is reachable and owned by the test deployment
  first. Verify callback, exchange, linked account, logout and protected redirect.
  If unavailable, use a dedicated test profile on the approved staging origin
  with the same assertions. Pause for a human challenge. Never disable Turnstile
  for live verification. Check server acceptance, expired/reused token rejection
  and retry on the intended domain. Keep real credentials away from fixture labs.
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
