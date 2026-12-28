# Put the five-service stack online

[Tiếng Việt](DEPLOY_SPLIT_VI.md)

Follow one of the two ways from top to bottom.

| Way | For | What it needs |
|---|---|---|
| **A. Server** (sections 1 to 9) | A real address that stays online | A VPS with 4 vCPU, 8 GiB of memory, 100 GB of disk, x86-64 and Linux |
| **B. Tunnel** (sections 1, 2 and 10) | A test with the phone for some hours | Your own computer and Cloudflare |

`scripts/split/hosted.sh` does the work. It refuses to start with a demo setting, a missing value or a
certificate that phones do not trust, and says which one. Run it without a command to see all commands.
Everything private is in `~/.local/state/devflow-hosted` (called *state* below), never in the repository.

## 1. Prepare

- [ ] **Domain** with DNS at Cloudflare. Two names: `app.` for the app and the API, `files.` for attached files.
- [ ] **Turnstile** widget: Cloudflare, Turnstile, *Add widget*, host name `app.<domain>`. Keep the site key and the secret key.
- [ ] **SMTP** account, for example Brevo. Verify the sender and set SPF and DKIM for the domain. Some providers accept only
      known IP addresses: allow the address of the server.
- [ ] **GitHub OAuth app** (optional): callback `https://app.<domain>/api/v1/auth/oauth/github/callback`.
- [ ] **AI key** (optional): Gemini or OpenAI, with a spending limit.
- [ ] **GitHub App** (optional, for reviewers and checks): [README](../scripts/split/README.md#pull-request-details-from-github).
      Set it up after the first deploy, because it needs the ID of a connected repository.

For way A also:

- [ ] **Server** with Docker Engine 28 or newer, Compose 2.30 or newer, git, Python 3, OpenSSL 3.2 or newer, curl and jq. Use a user
      in the `docker` group. Allow SSH with keys only, and only ports 22 and 443 in the provider's firewall.
      Docker opens its ports past `ufw`.
- [ ] **DNS**: an A record for `app` and for `files` to the server, *DNS only* (grey cloud). No AAAA record.

## 2. Settings

On the machine that will run the stack:

```sh
git clone https://github.com/N-Tien-L/DevFlow.git && cd DevFlow
git checkout --detach <commit>            # a release is one commit, without local changes
scripts/split/hosted.sh init
nano ~/.local/state/devflow-hosted/hosted.env
```

- [ ] Fill `hosted.env`. Each setting says what it does, where to get it and what fails without it
      ([template](../deploy/split/hosted.env.example)).
- [ ] Fill the empty files in *state*`/secrets`: `auth_turnstile`, `smtp_password` and, if you use them,
      `auth_github_client` and `ai_provider_key`. They are read-only: `chmod u+w` first, `chmod 0444` afterwards.
- [ ] **Copy *state*`/secrets` and *state*`/backup_key` to another safe place.** No backup contains them, and none can be
      read without them.

## 3. Certificate (server only)

Port 80 stays closed, so prove the domain through DNS. For example with [acme.sh](https://github.com/acmesh-official/acme.sh)
as the same user, and a Cloudflare token that may only edit this DNS zone:

```sh
export CF_Token=... CF_Zone_ID=...
acme.sh --issue --server letsencrypt --dns dns_cf -d app.<domain> -d files.<domain>
mkdir -p -m 700 ~/cert
acme.sh --install-cert --ecc -d app.<domain> --fullchain-file ~/cert/chain.pem --key-file ~/cert/key.pem \
  --reloadcmd "cd ~/DevFlow && scripts/split/hosted.sh certificate ~/cert/chain.pem ~/cert/key.pem"
```

- [ ] The last command answers `Certificate installed`. acme.sh repeats it after each renewal.

## 4. First deploy

Build on your computer, so that the server does not need the memory for it. Your computer needs the same commit and no password
or key. The site key is public. You can also run `build` on the server before anything else runs there.

```sh
scripts/split/hosted.sh build <site key>               # your computer
scripts/split/hosted.sh save ~/devflow-images.tar.gz   # prints a checksum
scp ~/devflow-images.tar.gz <server>:
scripts/split/hosted.sh load ~/devflow-images.tar.gz <checksum>   # server, in ~/DevFlow
scripts/split/hosted.sh check
scripts/split/hosted.sh up
```

- [ ] `up` ends with `Release ... runs at https://app.<domain>`.
- [ ] `scripts/split/hosted.sh status` shows every container healthy, and only `0.0.0.0:443` is public.
- [ ] From another network, `nc -zv <server> 5432`, `8080`, `9000`, `9090` and `3001` all fail.
- [ ] Run `scripts/split/hosted.sh backup first` and copy *state*`/backups/first` to another machine.

## 5. First account

- [ ] Open `https://app.<domain>/register`, sign up, open the link in the email and create a workspace. There is no
      administrator: whoever creates a workspace owns it. Anybody can register.
- [ ] Attach a file to a card and open it again.
- [ ] Connect a repository in the workspace settings, copy the webhook address and secret to GitHub and wait for the green ping.
- [ ] Open the app on a phone with mobile data, then run `scripts/split/hosted.sh watch 1`. It must not warn that
      `every address is private`.
- [ ] Read-only check. Take `accessToken` from the browser (developer tools, *Session storage*, `devflow.session.v1`). It
      lives for 15 minutes. The check only reads, and fails if an answer sets a cookie:

```sh
(umask 077; cat > /tmp/token)     # paste, Enter, Ctrl-D
SMOKE_ACCESS_TOKEN_FILE=/tmp/token scripts/split/hosted.sh probe; rm /tmp/token
```

## 6. Mobile app

| Setting | Value |
|---|---|
| `EXPO_PUBLIC_API_URL` | `https://app.<domain>`, without a slash at the end. Realtime uses `wss://` and `/ws` on the same host |
| GitHub sign-in | Same OAuth app. The app comes back through `devflow://oauth/github/callback`, which needs a development or release build: Expo Go cannot open it |
| Bot check | Set `DEVFLOW_MOBILE_TURNSTILE_HOSTNAME` only if the app shows the check on a page of another host. Allow that host in the widget too |
| Push | `NOTIFICATION_PUSH_ENABLED=true`, and an app build with push credentials |

- [ ] On the phone: sign in, open a board, move a card on the web and see it move, open the inbox.

After a change in `hosted.env`, run `scripts/split/hosted.sh up` again. A new Turnstile site key needs a new `build`.

## 7. Upgrade and roll back

```sh
git fetch origin
scripts/split/hosted.sh load <file> <checksum>   # images of the new commit, as in section 4
scripts/split/hosted.sh upgrade <new commit>
scripts/split/hosted.sh probe                    # with a new token, as in section 5
scripts/split/hosted.sh watch 30
```

`upgrade` closes the app, writes the backup `before-<commit>-<time>`, checks the new commit out, migrates and starts one
service after another.

**Stop and go back** when `upgrade` or `watch` fails, sign-in fails, somebody sees data of another workspace, events get lost, or
realtime stays away. To close the app at once: `scripts/split/hosted.sh down`. It keeps all data.

```sh
scripts/split/hosted.sh rollback <old commit>
```

`rollback` keeps the data. It first closes the routes that only the new version has, waits until no event is left that the
old version does not know, and then starts the old version. If it refuses, follow
[the replay instructions](../scripts/split/README.md#replaying-a-quarantined-event) and repeat it.

### If an upgrade fails

1. `scripts/split/hosted.sh rollback <old commit>`.
2. If that fails too, restore the backup from before the upgrade (section 8). You lose what was written after it.

## 8. Back up and restore

`scripts/split/hosted.sh backup` closes the app for about a minute and writes the databases and the files, encrypted, to *state*`/backups`.

- [ ] Run it every night, for example with cron, and set `SPLIT_BACKUP_OFFHOST_HOOK` to a script that copies the set to another
      machine. Delete old sets yourself.

To restore, on the same or on a new server with your copy of *state*:

```sh
git checkout --detach <commit of the set>      # an upgrade backup belongs to the OLD commit
scripts/split/hosted.sh down                   # if something still runs
# Keep the damaged volumes: set another COMPOSE_PROJECT_NAME in hosted.env, for example devflow-hosted-2
scripts/split/hosted.sh restore <name>
```

It starts nothing until rows, files and privileges match the set. Queued events are sent again from the databases. Sign in and
look at a card with a file. Then point the DNS records to the server if it is a new one.

## 9. What to watch

- `scripts/split/hosted.sh watch 30` stops with an error when a service is unhealthy for 2 minutes, more than 1 % of the answers are
  5xx over 5 minutes, or p95 stays above 1 s for 10 minutes.
- `scripts/split/hosted.sh status`: memory near a limit, a full disk, the end of the certificate.
- Graphs: `ssh -L 3001:127.0.0.1:3001 <server>`, then `http://127.0.0.1:3001`, user `admin`, password in
  *state*`/secrets/grafana_admin_password`. Look at quarantined events. There are no alarms.
- The usage pages of the AI and the SMTP provider.

## 10. A test through a Cloudflare Tunnel

The stack listens on loopback only, and `cloudflared` carries the traffic. Use a **named** tunnel of your account. A quick
`trycloudflare.com` address changes at each start and has one name only, so sign-in, GitHub and attached files fail.

**What becomes public**: the whole app for everybody who knows the address, registration included, and the files through signed links.
Grafana, Prometheus, the databases and your other ports do not. Cloudflare can read the traffic, because it ends TLS.

- [ ] Section 2 with `DEVFLOW_TUNNEL=true` and `DEVFLOW_EDGE_PORT=8443`. No certificate and no DNS record: both come from this way.
- [ ] `scripts/split/hosted.sh build <site key>` and `scripts/split/hosted.sh up`.
- [ ] Create the tunnel:

```sh
cloudflared tunnel login
cloudflared tunnel create devflow
cloudflared tunnel route dns devflow app.<domain>
cloudflared tunnel route dns devflow files.<domain>
```

- [ ] Write `~/.cloudflared/config.yml`:

```yaml
tunnel: devflow
credentials-file: /home/<you>/.cloudflared/<tunnel id>.json
ingress:
  - hostname: app.<domain>
    service: https://127.0.0.1:8443
    originRequest: {originServerName: app.<domain>, caPool: /home/<you>/.local/state/devflow-hosted/secrets/tls_fullchain}
  - hostname: files.<domain>
    service: https://127.0.0.1:8443
    originRequest: {originServerName: files.<domain>, caPool: /home/<you>/.local/state/devflow-hosted/secrets/tls_fullchain}
  - service: http_status:404
```

- [ ] `cloudflared tunnel run devflow`. The app is public from here on. Continue with sections 5 and 6.

**Limit it**: in Cloudflare, *Security*, *WAF*, block every request to both names that does not come from your country or from the
address of your phone. GitHub webhooks then need an exception for `/api/v1/gitci/webhook/github`. Do not put Cloudflare Access in
front: the mobile app cannot pass its sign-in page.

**Stop it**: Ctrl-C in `cloudflared`, then `cloudflared tunnel delete devflow`, delete the two DNS records, and run
`scripts/split/hosted.sh down`.

## 11. Limits

- `rollback` was rehearsed from the version that deletes cards and boards to the one before it. The databases keep the newer
  migrations, and what was deleted stays deleted. Before a later upgrade, check that its migrations only add things. If one removes
  or changes something the old version uses, only a restore (section 8) brings the old version back.
- The app is closed during an upgrade, a backup and a restore. One server, no failover.
- Behind the orange cloud of Cloudflare, all visitors would share the limits by address. Use *DNS only*, or way B.
- See also [the remaining limitations of the split stack](SPLIT_STACK_LIMITATIONS.md).
