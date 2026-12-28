"""Opt-in live QA checks. Only fixed status codes reach the evidence file."""
import argparse
import datetime
import imaplib
import json
import os
from pathlib import Path
import re
import shlex
import signal
import socket
import smtplib
import ssl
import subprocess as sp
import tempfile
import time
import urllib.error
import urllib.request

QA = Path(__file__).resolve().parent
HOME = Path.home()
STATE = HOME / ".local/state/devflow-qa"
SDK = Path(os.getenv("ANDROID_HOME", HOME / "Android/Sdk"))
CHECKS = ("web", "lab", "oauth", "github", "discord", "mail", "device")
SAFE = {k: v for k, v in os.environ.items() if k in {
    "HOME", "PATH", "USER", "LANG", "DISPLAY", "XAUTHORITY", "WAYLAND_DISPLAY",
    "XDG_RUNTIME_DIR", "JAVA_HOME", "ANDROID_HOME", "DBUS_SESSION_BUS_ADDRESS"}}


class Blocked(Exception):
    pass


def credentials(folder, *keys):
    values = {}
    for name in (".env", ".devflow-oauth.env"):
        path = folder / name
        if path.is_file():
            for line in path.read_text().splitlines():
                key, _, raw = line.removeprefix("export ").partition("=")
                if key.strip() in keys:
                    parts = shlex.split(raw, comments=True)
                    values[key.strip()] = " ".join(parts)
    if not all(values.get(k) for k in keys):
        raise Blocked("missing test settings")
    return [values[k] for k in keys]


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def get(url, headers=None):
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    with opener.open(urllib.request.Request(url, headers=headers or {}), timeout=20) as r:
        return json.load(r)


def github(args):
    if not re.fullmatch(r'[\w.-]+/[\w.-]+', args.sandbox, re.ASCII) or '..' in args.sandbox:
        raise Blocked("set --sandbox OWNER/REPO")
    token, = credentials(args.env_dir, "GITHUB_TEST_ACTIONS_TOKEN")
    result = get("https://api.github.com/repos/" + args.sandbox + "/actions/runs?per_page=1",
                 {"Authorization": "Bearer " + token})
    if not isinstance(result.get("workflow_runs"), list):
        raise ValueError()


def discord(args):
    url, = credentials(args.env_dir, "DISCORD_TEST_WEBHOOK_URL")
    if not re.fullmatch(r'https://discord\.com/api/webhooks/[0-9]+/[A-Za-z0-9._-]+', url):
        raise Blocked("unexpected webhook origin or path")
    if get(url, {"User-Agent": "DevFlowQA (https://github.com/N-Tien-L/DevFlow, 1.0)"}).get("id") != url.split("/")[-2]:
        raise ValueError()


def mail(args):
    login, key, account, password = credentials(args.env_dir, "BREVO_SMTP_LOGIN",
        "BREVO_SMTP_KEY", "TEST_EMAIL_ADDRESS", "TEST_EMAIL_APP_PASSWORD")
    if not account.lower().endswith("@gmail.com"):
        raise Blocked("requires Gmail test mailbox")
    context = ssl.create_default_context()
    with smtplib.SMTP("smtp-relay.brevo.com", 587, timeout=20) as client:
        client.starttls(context=context)
        client.login(login, key)
    with imaplib.IMAP4_SSL("imap.gmail.com", 993, ssl_context=context, timeout=20) as inbox:
        inbox.login(account, "".join(password.split()))
        if inbox.select("INBOX", readonly=True)[0] != "OK":
            raise ValueError()


def command(*cmd, timeout=60, data=b"", env=SAFE):
    return sp.run(cmd, input=data, env=env, timeout=timeout, stdout=sp.PIPE,
                  stderr=sp.DEVNULL, check=True).stdout.decode()


def web(args, fixture=None):
    modules = os.getenv("QA_NODE_MODULES", str(HOME / ".local/state/devflow-lan-smoke/playwright/node_modules"))
    if not (Path(modules) / "playwright").is_dir():
        raise Blocked("set QA_NODE_MODULES to trusted Playwright installation")
    command("node", QA / "browser.cjs", env=dict(SAFE, NODE_PATH=modules),
            data=json.dumps(fixture).encode(), timeout=120)


def oauth(args):
    launcher = HOME / ".agents/skills/devflow-local/scripts/run-github-smoke.py"
    if not launcher.is_file() or args.env_dir.resolve() != (HOME / "Projects/DevFlow").resolve():
        raise Blocked("requires dedicated local OAuth launcher and default account directory")
    command("python3", launcher, timeout=300)


def lab(args):
    sha = command("git", "rev-parse", "--verify", "HEAD").strip()
    proc = sp.Popen([QA / "setup-lab.sh", sha, "--up"], stdout=sp.PIPE,
                    stderr=sp.DEVNULL, env=SAFE, text=True)
    root = None
    try:
        for line in proc.stdout:
            if line.startswith("Lab: "):
                root = Path(line.strip()[5:])
                print("Lab:", root, flush=True)
        if proc.wait() or not root:
            raise Blocked("lab setup failed or stack busy")
        src = root / "src"
        project = (root / ".qa-lab").read_text().strip()
        email = command("docker", "exec", project + "-postgres-1", "psql", "-U", "postgres",
                        "-d", "devflow_auth", "-XAtc",
                        "select email from users where email like 'owner+%@fixture.devflow.local'").strip()
        if not re.fullmatch(r'owner\+[^@\s]+@fixture\.devflow\.local', email):
            raise ValueError()
        web(args, dict(email=email, password=(src / "state/secrets/logins/owner").read_text().strip()))
    finally:
        if proc.poll() is None:
            proc.terminate()
            proc.wait()
        if root:
            command(QA / "cleanup.sh", root, timeout=300)


def expo(args, shell):
    project = args.mobile_dir.resolve()
    cli = project / "node_modules/.bin/expo"
    if not cli.is_file():
        raise Blocked("install mobile dependencies first")
    if args.expo_apk:
        shell("install", "-r", args.expo_apk.resolve())
    if "package:host.exp.exponent" not in shell("shell", "pm", "list", "packages").splitlines():
        raise Blocked("provide trusted --expo-apk")
    with socket.socket() as test:
        test.bind(("127.0.0.1", 18091))
    env = dict(SAFE, CI="1", EXPO_OFFLINE="1", EXPO_NO_DOTENV="1", EXPO_NO_TELEMETRY="1",
               EXPO_PUBLIC_API_URL="http://127.0.0.1:38656/api/v1")
    metro = sp.Popen([cli, "start", "--go", "--localhost", "--port", "18091"],
                     cwd=project, env=env, start_new_session=True,
                     stdout=sp.DEVNULL, stderr=sp.DEVNULL)
    try:
        for _ in range(60):
            if metro.poll() is not None:
                raise Blocked("Metro exited")
            try:
                with socket.create_connection(("127.0.0.1", 18091), timeout=1):
                    break
            except OSError:
                time.sleep(1)
        else:
            raise Blocked("Metro timeout")
        shell("reverse", "tcp:18091", "tcp:18091")
        shell("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d",
              "exp://127.0.0.1:18091", "host.exp.exponent")
        for _ in range(40):
            time.sleep(3)
            shell("shell", "uiautomator", "dump", "/sdcard/qa.xml")
            ui = shell("exec-out", "cat", "/sdcard/qa.xml")
            if "login-email-input" in ui and "login-password-input" in ui:
                return
        raise Blocked("mobile login screen not observed")
    finally:
        if metro.poll() is None:
            os.killpg(metro.pid, signal.SIGTERM)
            try:
                metro.wait(timeout=10)
            except sp.TimeoutExpired:
                os.killpg(metro.pid, signal.SIGKILL)
                metro.wait()


def device(args):
    adb = SDK / "platform-tools/adb"
    emulator = SDK / "emulator/emulator"
    if "DevFlow_QA" not in command(emulator, "-list-avds").splitlines():
        raise Blocked("missing DevFlow_QA AVD")
    if "emulator-" in command(adb, "devices"):
        raise Blocked("another emulator is running")
    proc = sp.Popen([emulator, "-avd", "DevFlow_QA", "-read-only", "-no-snapshot",
                     "-no-window", "-no-audio", "-port", "5580"], env=SAFE,
                    stdout=sp.DEVNULL, stderr=sp.DEVNULL, start_new_session=True)
    try:
        def shell(*args):
            return command(adb, "-s", "emulator-5580", *args, timeout=15)
        for _ in range(90):
            if proc.poll() is not None:
                raise Blocked("emulator startup failed")
            if "emulator-5580\tdevice" in command(adb, "devices"):
                if shell("shell", "getprop", "sys.boot_completed").strip() == "1":
                    break
            time.sleep(2)
        else:
            raise Blocked("boot timeout")
        if shell("emu", "avd", "name").splitlines()[0] != "DevFlow_QA":
            raise Blocked("wrong emulator")
        if args.mobile_dir:
            expo(args, shell)
        else:
            package = "io.devflow.mobile"
            if "package:" + package not in shell("shell", "pm", "list", "packages", package).splitlines():
                raise Blocked("provide --mobile-dir or install a QA build")
            shell("shell", "monkey", "-p", package, "1")
            time.sleep(5)
            if not re.search(r'mCurrentFocus=.*io\.devflow\.mobile/', shell("shell", "dumpsys", "window")):
                raise ValueError()
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=30)
        except sp.TimeoutExpired:
            proc.kill()
            proc.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checks", nargs="+", choices=CHECKS)
    parser.add_argument("--env-dir", type=Path, default=HOME / "Projects/DevFlow")
    parser.add_argument("--sandbox", default="")
    parser.add_argument("--mobile-dir", type=Path)
    parser.add_argument("--expo-apk", type=Path)
    args = parser.parse_args()
    os.umask(0o077)
    STATE.mkdir(parents=True, exist_ok=True)
    folder = Path(tempfile.mkdtemp(prefix="live-", dir=STATE))
    print("Evidence:", folder, flush=True)
    report = dict(utc=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                  checkout=command("git", "rev-parse", "--verify", "HEAD").strip(),
                  checks={name: "NOT RUN" for name in CHECKS})
    for name in dict.fromkeys(args.checks):
        try:
            globals()[name](args)
            status = "PASS"
        except urllib.error.HTTPError as exc:
            status = "FAIL HTTP " + str(exc.code)
        except Blocked as exc:
            status = "BLOCKED " + str(exc)
        except Exception as exc:
            status = "FAIL " + type(exc).__name__
        print(name, status, flush=True)
        report["checks"][name] = status
        (folder / "summary.json").write_text(json.dumps(report, indent=2) + "\n")
    return int(any(report["checks"][name] != "PASS" for name in args.checks))


if __name__ == "__main__":
    raise SystemExit(main())
