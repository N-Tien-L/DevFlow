#!/usr/bin/env python3
"""Register or resume a private E2E account. AI and real mail require explicit opt-in."""
import argparse
import email
from email.utils import getaddresses
from http.client import HTTPException
import imaplib
import json
import os
from pathlib import Path
import re
import secrets
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.request

import e2e_stack as stack
from e2e_stack import STATE, Blocked, read_env

TOKEN = re.compile(r"/verify-email\?token=([A-Za-z0-9_-]+)")
AUTH = "/api/v1/auth/"
TURNSTILE = "XXXX.DUMMY.TOKEN.XXXX"


class Unverified(Blocked):
    pass


def api(origin, context, path, body=None, token=None):
    headers = {"Origin": origin, "Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    request = urllib.request.Request(origin + path, json.dumps(body).encode() if body else None, headers)
    try:
        with stack.opener(context).open(request, timeout=180) as response:
            return json.loads(response.read() or "{}")
    except urllib.error.HTTPError as error:
        try:
            code = json.loads(error.read()).get("code", "")
        except (ValueError, AttributeError):
            code = ""
        if error.code == 403 and code == "EMAIL_NOT_VERIFIED":
            raise Unverified("email pending") from None
        raise Blocked(f"{path} answered {error.code}") from None


def mailed_token(settings, address):
    with imaplib.IMAP4_SSL("imap.gmail.com", 993, ssl_context=ssl.create_default_context(), timeout=20) as inbox:
        inbox.login(settings["TEST_EMAIL_ADDRESS"], "".join(settings["TEST_EMAIL_APP_PASSWORD"].split()))
        for _ in range(30):
            for folder in ("INBOX", '"[Gmail]/Spam"'):
                if inbox.select(folder, readonly=True)[0] != "OK":
                    continue
                for number in reversed(inbox.search(None, "TO", f'"{address}"')[1][0].split()):
                    message = email.message_from_bytes(inbox.fetch(number, "(RFC822)")[1][0][1])
                    if address not in {x.lower() for _, x in getaddresses(message.get_all("To", []))}:
                        continue
                    for part in message.walk():
                        text = (part.get_payload(decode=True) or b"").decode(errors="ignore")
                        found = TOKEN.search(text)
                        if found:
                            return found[1]
            time.sleep(4)
    raise Blocked("no verification mail within two minutes")


def local_token(port, address):
    base = f"http://127.0.0.1:{port}/api/v1/"
    client = stack.opener()

    def get(path):
        with client.open(base + path, timeout=10) as response:
            return json.load(response)

    for _ in range(30):
        for item in get("messages?limit=200")["messages"]:
            if not any(to["Address"].lower() == address for to in item["To"]):
                continue
            if not re.fullmatch("[A-Za-z0-9_-]+", item["ID"]):
                raise Blocked("invalid local message ID")
            body = get("message/" + item["ID"])
            found = TOKEN.search(body.get("Text", "") or body.get("HTML", ""))
            if found:
                return found[1]
        time.sleep(4)
    raise Blocked("no local verification mail within two minutes")


def check_ai(origin, context, bearer, name):
    path = AUTH + "workspaces"
    label = "E2E " + name
    owned = [w for w in api(origin, context, path, None, bearer)
             if w["name"] == label and w["role"] == "OWNER"]
    workspace = owned[0] if owned else api(origin, context, path, dict(name=label), bearer)
    draft = api(origin, context, "/api/v1/ai/board-drafts",
                dict(workspaceId=workspace["id"], description="A small web shop with login and checkout"), bearer)
    if not draft.get("columns") or not draft.get("tasks") or "offline mode" in json.dumps(draft).lower():
        raise Blocked("empty or offline AI draft")
    print("AI board draft received")


def sign_in(args, origin, context, mode, port):
    folder = STATE / "accounts"
    folder.mkdir(exist_ok=True, mode=0o700)
    saved = folder / (args.name + ".json")
    account = json.loads(saved.read_text()) if saved.is_file() else None

    def save(**updates):
        account.update(updates)
        temp = saved.with_suffix(".tmp")
        temp.write_text(json.dumps(account))
        temp.chmod(0o600)
        temp.replace(saved)

    def login():
        return api(origin, context, AUTH + "login", credentials)["accessToken"]

    # Older files were written only after verification.
    if account is None or not account.get("verified", True):
        settings = {}
        if mode == "real":
            if args.mail != "real":
                raise Blocked("pending registration requires permission and --mail real")
            settings = read_env(args.env_file)
            if not settings.get("TEST_EMAIL_APP_PASSWORD"):
                raise Blocked("missing test mailbox credentials")
            mailbox = settings["TEST_EMAIL_ADDRESS"].lower()
        else:
            mailbox = "qa@example.org"
        if not re.fullmatch(r"[a-z0-9._-]+@[a-z0-9.-]+", mailbox):
            raise Blocked("invalid test mailbox")
        local, domain = mailbox.split("@")
        prefix = f"{local}+e2e-{args.name}-"
        if account is None:
            account = dict(email=prefix + secrets.token_hex(3) + "@" + domain,
                           password="E2e!a" + secrets.token_urlsafe(18))
            save(registered=False, verified=False)
        if not re.fullmatch(re.escape(prefix) + "[0-9a-f]{6}@" + re.escape(domain), account["email"]):
            raise Blocked("pending address does not match test mailbox")

    credentials = dict(email=account["email"], password=account["password"], turnstileToken=TURNSTILE)
    if account.get("verified", True):
        return login()
    if not account.get("registered", True):
        api(origin, context, AUTH + "register", dict(credentials, fullName="E2E " + args.name))
        save(registered=True)
    elif account.get("verifying"):
        # The previous verify may have committed even if the response was lost.
        try:
            bearer = login()
        except Unverified:
            pass
        else:
            save(verified=True, verifying=False)
            return bearer
    address = account["email"]
    token = local_token(port, address) if mode == "local" else mailed_token(settings, address)
    save(verifying=True)
    api(origin, context, AUTH + "verify-email", dict(token=token, newPassword=account["password"]))
    save(verified=True, verifying=False)
    return login()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("name", help="short label of the account, for example owner")
    parser.add_argument("--env-file", type=Path, default=Path.home() / "Projects/DevFlow/.env.testing")
    parser.add_argument("--mail", choices=("real", "local"), help="assert stack mode and allow registration")
    parser.add_argument("--check-ai", action="store_true", help="request one draft using a reusable workspace")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-z]{1,20}", args.name):
        parser.error("name: lower case letters only")
    os.umask(0o077)
    try:
        mode = stack.mail_mode()
        if args.mail and args.mail != mode:
            raise Blocked("mail mode differs from stack")
        layout = stack.check_ports(starting=False)
        stack.verify_mail(mode)
        origin = "https://devflow.localhost:" + layout["DEVFLOW_EDGE_PORT"]
        context = ssl.create_default_context(cafile=STATE / "secrets/tls_fullchain")
        bearer = sign_in(args, origin, context, mode, layout["DEVFLOW_INBOX_PORT"])
        print("signed in")
        if args.check_ai:
            check_ai(origin, context, bearer, args.name)
        return 0
    except Blocked as error:
        print("BLOCKED", error)
    except (OSError, HTTPException, ValueError, KeyError, IndexError, TypeError, AttributeError,
            imaplib.IMAP4.error, subprocess.SubprocessError) as error:
        print("BLOCKED account setup:", type(error).__name__)
    return 2


if __name__ == "__main__":
    sys.exit(main())
