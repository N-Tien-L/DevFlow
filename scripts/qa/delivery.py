"""Use an existing sandbox failure, sign local deliveries and observe actual providers."""
from datetime import datetime, timezone
from email import message_from_bytes, policy
from email.utils import parseaddr
import hmac
import imaplib
import json
import re
import secrets
import ssl
import time

from live import Blocked, get
from providers import require


def mailbox(account, password):
    inbox = imaplib.IMAP4_SSL("imap.gmail.com", 993, ssl_context=ssl.create_default_context(), timeout=20)
    inbox.login(account, "".join(password.split()))
    require(inbox.select("INBOX", readonly=True)[0] == "OK", "inbox")
    return inbox


def received(account, password, first, sender, task):
    with mailbox(account, password) as box:
        for _ in range(20):
            _, data = box.uid("search", None, f"UID {first}:*", "FROM", parseaddr(sender)[1])
            for uid in data[0].split():
                if int(uid) < first:
                    continue
                _, body = box.uid("fetch", uid, "(BODY.PEEK[])")
                message = message_from_bytes(body[0][1], policy=policy.default)
                part = message.get_body(preferencelist=("plain",))
                if part and task in part.get_content() and "CI failure" in part.get_content():
                    return True
            time.sleep(3)
    return False


def send(lab, link, repo, event, payload, delivery=None):
    raw = json.dumps(dict(repository=repo, **payload)).encode()
    sig = hmac.digest(link["webhookSecret"].encode(), raw, "sha256").hex()
    rid = link["repository"]["id"]
    r = lab.session.post(lab.base + "/api/v1/gitci/webhook/github?repositoryId=" + rid,
        data=raw, timeout=25, allow_redirects=False, headers={
            "Content-Type": "application/json", "X-GitHub-Event": event,
            "X-GitHub-Delivery": delivery or secrets.token_hex(16),
            "X-Hub-Signature-256": "sha256=" + sig})
    require(r.status_code in (200, 204), event)


def run(lab):
    args = lab.args
    if not args.send_test or not args.run_id or not re.fullmatch(r"[\w-]+/[\w-]+", args.sandbox):
        raise Blocked("notifications needs --send-test --sandbox OWNER/REPO --run-id ID")
    token, hook, user, key, sender, account, confirm, password = lab.keys(
        "GITHUB_TEST_ACTIONS_TOKEN", "DISCORD_TEST_WEBHOOK_URL", "BREVO_SMTP_LOGIN",
        "BREVO_SMTP_KEY", "BREVO_MAIL_FROM", "TEST_EMAIL_ADDRESS", "TEST_EMAIL", "TEST_EMAIL_APP_PASSWORD")
    require(re.fullmatch(r"https://discord\.com/api/webhooks/[0-9]+/[\w.-]+", hook), "Discord")
    require(account == confirm and re.fullmatch(r"[\w.+-]+@gmail\.com", account), "mailbox")
    gh = get(f"https://api.github.com/repos/{args.sandbox}/actions/runs/{args.run_id}",
             {"Authorization": "Bearer " + token})
    require(gh["conclusion"] == "failure" and gh["repository"]["full_name"] == args.sandbox, "sandbox failure")
    repo = dict(id=int(gh["repository"]["id"]), full_name=args.sandbox)
    lab.record("github-run", "PASS")
    with mailbox(account, password) as box:
        first = int(box.response("UIDNEXT")[1][0])
    lab.secret("brevo", key)
    lab.env.update(SMTP_USER=user, SMTP_FROM=sender)
    lab.configure("""  notification:
    environment:
      MAIL_HOST: smtp-relay.brevo.com
      MAIL_PORT: "587"
      MAIL_USERNAME: ${SMTP_USER}
      MAIL_FROM: ${SMTP_FROM}
      MAIL_PASSWORD_FILE: /run/secrets/brevo
      MAIL_STARTTLS: "true"
    volumes:
      - ${SPLIT_SECRETS}/brevo:/run/secrets/brevo:ro
""", "notification")
    # Only the disposable owner's verified mailbox is replaced. Never alter shared users.
    require(re.fullmatch(r"owner\+[\w.-]+@fixture\.devflow\.local", lab.email), "fixture")
    lab.sql("auth", f"update users set email='{account}' where email='{lab.email}'")
    lab.email = account
    call = lab.request
    auth = call("/auth/login", dict(email=account, password=lab.password))
    lab.session.headers.update(Authorization="Bearer " + auth["accessToken"])
    owner = call("/auth/me")["id"]
    w = lab.sql("auth", "select id from workspaces where slug like 'fixture-ws-a-%'")
    board = lab.sql("board", "select id from boards where name='Demo Board'")
    col = lab.sql("board", "select id from public.columns where status_category='TODO'")
    task = call("/columns/" + col + "/tasks", dict(title="DevFlow QA signed CI", assigneeIds=[owner]))
    require(task["taskKey"] in gh["head_commit"]["message"], "sandbox commit must reference fixture task")
    prefs = call("/notifications/preferences")
    channels = {k: dict(inApp=True, email="IMMEDIATE" if k == "CI_FAILURE" else "OFF")
                for k in ("ASSIGNMENT", "COMMENT", "MENTION", "CI_FAILURE", "DEADLINE_RISK")}
    call("/notifications/preferences", dict(version=prefs["version"], zoneId="UTC", digestTime="00:00", emailLanguage="en",
                                            channels=channels), "PUT")
    link = call("/gitci/workspaces/" + w + "/repositories", dict(repository=args.sandbox, boardId=board))
    lab.secret("gitci_github_logs", f'{link["repository"]["id"]} {repo["id"]} {token}\n')
    lab.env["DEVFLOW_GITHUB_LOGS"] = "true"
    lab.stack("compose", "up", "-d", "--wait", "--no-deps", "--force-recreate", "gitci")
    call("/workspaces/" + w + "/webhooks", dict(label="QA", url=hook, platform="DISCORD",
                                               events=["CI_FAILURE"], enabled=True))
    lab.session.headers.pop("Authorization")
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    sha = gh["head_sha"]
    send(lab, link, repo, "ping", dict(zen="QA", hook_id=1))
    send(lab, link, repo, "push", dict(ref="refs/heads/" + gh["head_branch"], after=sha,
         commits=[dict(id=sha, message=gh["head_commit"]["message"], timestamp=now)]))
    for _ in range(25):
        if lab.sql("board", "select count(*) from board_audit_events where cause='GIT'") == "1":
            break
        time.sleep(1)
    else:
        raise AssertionError("push")
    event = dict(action="completed", workflow_run=dict(id=gh["id"], run_attempt=gh["run_attempt"],
                 head_sha=sha, head_branch=gh["head_branch"], conclusion="failure", updated_at=now))
    delivery = secrets.token_hex(16)
    for _ in range(2):
        send(lab, link, repo, "workflow_run", event, delivery)
    lab.record("local-signed-redelivery", "PASS")
    # Creation and later summary enrichment are independent deliveries.
    deadline = time.monotonic() + 150
    while True:
        log = lab.sql("gitci", "select log_status from ci_failures")
        state = lab.sql("ai", "select state from split_ai_ci_summary_jobs")
        source = lab.sql("ai", "select source from ai_ci_summaries")
        summary = lab.sql("ai", "select summary_markdown from ai_ci_summaries")
        content = lab.sql("notification", "select content from notifications where type='ci.task_failed'")
        sent = lab.sql("notification", "select status from chat_webhook_deliveries")
        if (summary and content == summary and sent == "SENT") or time.monotonic() >= deadline:
            break
        if state in ("UNCERTAIN", "OUTPUT_REJECTED", "EXCERPT_UNAVAILABLE") and content and sent == "SENT":
            break
        time.sleep(2)
    lab.record("log-ready", log == "READY")
    lab.record("summary-state", state if state in ("PENDING", "READING", "IN_FLIGHT", "UNCERTAIN",
               "EXCERPT_UNAVAILABLE", "OUTPUT_REJECTED", "COMPLETE") else "missing or duplicate")
    lab.record("summary-source", source if source in ("LLM", "FALLBACK") else "missing or duplicate")
    lab.record("summary-matches-inbox", bool(summary and content == summary))
    lab.record("ci-items", int(lab.sql("notification",
               "select count(*) from notifications where type='ci.task_failed'")))
    complete = (log == "READY" and source == "LLM" and state == "COMPLETE"
                and summary and content == summary and lab.args.evidence["ci-items"] == 1)
    lab.record("one-llm-notification", "PASS" if complete else "FAIL")
    require(content, "inbox")
    checks = {
        "Discord-sent": lambda: lab.sql("notification",
            "select status,attempts from chat_webhook_deliveries") == "SENT|1",
        "web-bell": lambda: lab.browser("bell", dict(auth=auth, board=board, summary=content)),
        "Gmail-CI": lambda: received(account, password, first, sender, task["id"]),
    }
    if args.mobile_dir:
        from mobile_inbox import verify
        checks["Android-inbox"] = lambda: verify(lab, content)
    else:
        lab.record("Android-inbox", "NOT RUN")
    failed = []
    for name, check in checks.items():
        try:
            require(check() is not False, name)
            lab.record(name, "PASS")
        except Exception as error:
            lab.record(name, "FAIL " + type(error).__name__)
            failed.append(name)
    require(complete and not failed, "delivery checks")
