#!/usr/bin/env python3
"""The one stack for E2E tests: all five services, set up from .env.testing.

It wraps scripts/split/demo.sh with a fixed project, turns .env.testing into the secret files and
variables that the stack reads, and records which revision was built. Values are never printed.
The .env of the checkout is for the monolith, so Compose is told not to read it: its MFA key name alone
keeps Auth from starting.
"""
import argparse
import hashlib
from http.client import HTTPException
import ipaddress
import json
import os
from pathlib import Path
import re
import socket
import subprocess as sp
import sys
import urllib.request

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "split"))
from ai_url import reviewed_ai_url

PROJECT = "devflow-e2e"
STATE = Path(os.environ.get("DEVFLOW_E2E_STATE", Path.home() / ".local/state" / PROJECT))
# Ports and the network range can be moved when another stack holds the defaults.
PASSTHROUGH = ("HOME", "PATH", "USER", "LANG", "XDG_RUNTIME_DIR", "DOCKER_HOST", "DOCKER_CONTEXT",
               "DOCKER_CONFIG", "TMPDIR", "DEVFLOW_EDGE_PORT", "DEVFLOW_STORAGE_PORT", "DEVFLOW_INBOX_PORT",
               "DEVFLOW_APPS_PREFIX")
AI_SETTINGS = ("OPENAI_MODEL", "GEMINI_MODEL", "AI_CHAT_MODEL", "AI_QA_MODEL", "AI_BREAKDOWN_MODEL",
               "AI_CI_SUMMARY_MODEL", "DEVFLOW_AI_SUGGESTEDFIX_MODEL", "DEVFLOW_AI_AICHECKLIST_MODEL",
               "DEVFLOW_AI_TASKSUMMARY_MODEL", "DEVFLOW_AI_BOARDDRAFT_MODEL", "AI_STRUCTURED_OUTPUT_ENABLED")


# What ends up in the running stack. Editing documentation does not make a build stale.
BUILT = ("backend", "frontend", "deploy", "scripts/split", "compose.split*.yml")


class Blocked(Exception):
    pass


def read_env(path):
    if not path.is_file():
        raise Blocked(f"missing {path}")
    values = {}
    for line in path.read_text().splitlines():
        key, separator, raw = line.strip().removeprefix("export ").partition("=")
        if separator and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key.strip()):
            value = raw.strip()
            quoted = re.fullmatch(r"""(['"])(.*?)\1(?:\s+#.*)?""", value)
            if quoted:
                value = quoted[2]
            else:
                value = re.split(r"\s+#", value, maxsplit=1)[0]
            values[key.strip()] = value
    return values


def ai_config(settings):
    provider = settings.get("AI_PROVIDER") or "gemini"
    if provider not in ("gemini", "openai"):
        raise Blocked("AI_PROVIDER must be gemini or openai")
    key_name = provider.upper() + "_API_KEY"
    if not settings.get(key_name):
        raise Blocked(f"missing {key_name}")
    if not re.fullmatch(r"[!-~]+", settings[key_name]):
        raise Blocked("invalid provider key format")
    base = settings.get("OPENAI_BASE_URL", "").rstrip("/").removesuffix("/v1")
    if settings.get("OPENAI_BASE_URL") and not reviewed_ai_url(base):
        raise Blocked("unsafe OPENAI_BASE_URL")
    if settings.get("AI_REQUIRE_PROVIDER") not in (None, "", "true", "false"):
        raise Blocked("AI_REQUIRE_PROVIDER must be true or false")
    return provider, key_name, base


def project_env():
    return dict(COMPOSE_PROJECT_NAME=PROJECT, DEVFLOW_DEMO_PROJECT=PROJECT, DEVFLOW_DEMO_STATE=str(STATE),
                COMPOSE_DISABLE_ENV_FILE="1")


def plan(settings, mail):
    """Variables and secret files for the stack, plus what each integration got."""
    env = dict(project_env(), MCP_APPROVED_USERS="*", DEVFLOW_CI_MEMORY="true")
    secrets, report = {}, {}
    provider, key_name, base = ai_config(settings)
    secrets["ai_provider_key"] = settings[key_name]
    env.update(DEVFLOW_AI_PROVIDER=provider, DEVFLOW_AI_OFFLINE="false",
               # The stack appends /v1 itself.
               OPENAI_BASE_URL=base, AI_REQUIRE_PROVIDER=settings.get("AI_REQUIRE_PROVIDER") or "true",
               **{name: settings.get(name, "") for name in AI_SETTINGS})
    report["ai"] = provider

    def given(*names):
        return all(settings.get(name) for name in names)

    if mail == "real":
        if not given("BREVO_SMTP_LOGIN", "BREVO_SMTP_KEY", "BREVO_MAIL_FROM"):
            raise Blocked("missing BREVO_* settings, or use --mail local")
        secrets["smtp_password"] = settings["BREVO_SMTP_KEY"]
        env.update(DEVFLOW_SMTP="true", DEVFLOW_MAIL_HOST="smtp-relay.brevo.com",
                   DEVFLOW_MAIL_USERNAME=settings["BREVO_SMTP_LOGIN"], DEVFLOW_MAIL_FROM=settings["BREVO_MAIL_FROM"])
    report["mail"] = "Brevo, really sent" if mail == "real" else "local inbox"

    if given("GITHUB_OAUTH_TEST_CLIENT_ID", "GITHUB_OAUTH_TEST_CLIENT_SECRET"):
        secrets["auth_github_client"] = settings["GITHUB_OAUTH_TEST_CLIENT_SECRET"]
        env.update(GITHUB_OAUTH_ENABLED="true", GITHUB_OAUTH_CLIENT_ID=settings["GITHUB_OAUTH_TEST_CLIENT_ID"])
        report["github_oauth"] = "on"
    else:
        report["github_oauth"] = "off (no test OAuth app)"

    env["DEVFLOW_CHAT_WEBHOOKS"] = "true"
    report["chat_webhooks"] = "on" if given("DISCORD_TEST_WEBHOOK_URL") else "on (no test webhook address)"
    report["turnstile"] = "Cloudflare test keys"
    # These overlays require repository bindings, not just a GitHub token.
    for switch in ("DEVFLOW_GITHUB_LOGS", "DEVFLOW_GITHUB_APP"):
        if settings.get(switch) == "true":
            env[switch] = "true"
        report[switch] = env.get(switch, "off")
    if "DEVFLOW_GITHUB_LOGS" in env:
        env.pop("DEVFLOW_CI_MEMORY")  # local log directory conflicts with live GitHub logs
    return env, secrets, report


def revision(repo):
    def git(*args):
        return sp.check_output(["git", "-C", repo, *args])
    diff = git("diff", "--binary", "--no-ext-diff", "HEAD", "--", *BUILT)
    paths = git("ls-files", "-z", "--others", "--exclude-standard", "--", *BUILT)
    digest = hashlib.sha256(diff)
    for name in paths.split(b"\0")[:-1]:
        path = repo / os.fsdecode(name)
        data = os.readlink(path).encode() if path.is_symlink() else path.read_bytes()
        digest.update(name + b"\0" + hashlib.sha256(data).digest())
    return dict(repo=str(repo), commit=git("rev-parse", "HEAD").decode().strip(),
                changes=digest.hexdigest() if diff or paths else "none")


def fingerprint(env, secrets):
    return hashlib.sha256(json.dumps([env, secrets], sort_keys=True).encode()).hexdigest()


def file_hash(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jars(repo):
    modules = ("gateway", "service-auth", "service-board", "service-gitci", "service-ai", "service-notification")
    return {m: file_hash(repo / "backend" / m / "build/libs/boot.jar")
            for m in modules}


def demo(repo, env, *command):
    clean = {key: os.environ[key] for key in PASSTHROUGH if key in os.environ}
    sp.run(["bash", "scripts/split/demo.sh", *command], cwd=repo, env={**clean, **env}, check=True)


def write_secrets(secrets):
    """Returns True when a running container still holds an older value."""
    folder, changed = STATE / "secrets", False
    for name, value in secrets.items():
        path = folder / name
        if path.is_file() and path.read_text() == value + "\n":
            continue
        changed = True
        new = folder / (name + ".new")
        new.unlink(missing_ok=True)
        new.write_text(value + "\n")
        new.chmod(0o444)  # Containers read it as another user. The folders above keep others out.
        new.replace(path)
    return changed


def running():
    out = docker("ps", "--filter", "label=com.docker.compose.project=" + PROJECT,
                 "--format", '{{.Names}}\t{{.Label "com.docker.compose.service"}}\t{{.Status}}')
    states = {}
    for line in out.splitlines():
        name, service, status = line.split("\t", 2)
        if name != f"{PROJECT}-{service}-1" or service in states:
            raise Blocked("unexpected container in E2E project")
        states[service] = status
    return states


PORTS = {"DEVFLOW_EDGE_PORT": ("web", 443, 8443), "DEVFLOW_STORAGE_PORT": ("web", 9000, 9000),
         "DEVFLOW_INBOX_PORT": ("mailpit", 8025, 8026)}
PREFIX = "DEVFLOW_APPS_PREFIX"


def docker(*args):
    return sp.check_output(["docker", *args], text=True, stderr=sp.PIPE, timeout=20).strip()


def published(service, port):
    binding = docker("port", f"{PROJECT}-{service}-1", f"{port}/tcp")
    match = re.fullmatch(r"127\.0\.0\.1:([0-9]{1,5})", binding)
    if not match:
        raise Blocked(f"expected one loopback binding for {service} {port}/tcp")
    return int(match[1])


def networks():
    ids = docker("network", "ls", "-q").split()
    if ids:
        template = '{{.Name}} {{eq (index .Labels "com.docker.compose.project") "' + PROJECT + '"}} {{json .IPAM.Config}}'
        for line in docker("network", "inspect", "--format", template, *ids).splitlines():
            name, owned, config = line.split(" ", 2)
            for entry in json.loads(config) or []:
                if entry.get("Subnet"):
                    yield owned == "true" and name == PROJECT + "_apps", entry["Subnet"]


def check_ports(starting=True):
    states = running()
    layout = {}
    for name, (service, target, default) in PORTS.items():
        actual = published(service, target) if service in states else None
        if actual and not starting and target == 443:
            print(f"Detected {PROJECT} https://devflow.localhost:{actual}")
        if not actual and not starting:
            raise Blocked(f"{service} is not running")
        value = os.environ.get(name, str(default if starting else actual))
        if not re.fullmatch("[0-9]{1,5}", value) or not 0 < int(value) <= 65535:
            raise Blocked(f"invalid {name}")
        port = int(value)
        if actual and actual != port:
            raise Blocked(f"{name} does not match {service} on {actual}")
        if str(port) in layout.values():
            raise Blocked("duplicate ports")
        if not actual:
            try:
                with socket.socket() as probe:
                    probe.bind(("127.0.0.1", port))
            except OSError:
                raise Blocked(f"port {port} unavailable") from None
        layout[name] = str(port)

    ranges = [(own, ipaddress.ip_network(cidr, strict=False)) for own, cidr in networks()]
    current = next((net for own, net in ranges if own and net.version == 4), None)
    if not starting and current is None:
        raise Blocked("missing apps network")
    prefix = os.environ.get(PREFIX, "10.213.85" if starting else str(current.network_address).rsplit(".", 1)[0])
    try:
        requested = ipaddress.IPv4Network(prefix + ".0/24")
    except ValueError:
        raise Blocked("invalid DEVFLOW_APPS_PREFIX") from None
    if current and current != requested:
        raise Blocked(f"DEVFLOW_APPS_PREFIX does not match {current}")
    if any(not own and requested.overlaps(net) for own, net in ranges):
        raise Blocked("apps subnet overlaps another Docker network")
    layout[PREFIX] = prefix
    return layout


def has_data():
    return PROJECT + "_pgdata" in docker("volume", "ls", "--format", "{{.Name}}").splitlines()


def mail_mode():
    path = STATE / "mail"
    mode = path.read_text().strip() if path.is_file() else None
    if mode not in ("local", "real"):
        raise Blocked("missing or invalid mail mode for existing data")
    return mode


def runtime_matches(service, expected):
    # Docker returns only matches against known, non-sensitive literals.
    template = '{{range .Config.Env}}' + ''.join(
        '{{if eq . "' + item + '"}}1{{end}}' for item in expected) + '{{end}}'
    return docker("inspect", "--format", template, f"{PROJECT}-{service}-1") == "1" * len(expected)


def verify_mail(mode):
    smtp = ("MAIL_HOST=smtp-relay.brevo.com", "MAIL_PORT=587", "MAIL_STARTTLS=true") if mode == "real" else (
        "MAIL_HOST=mailpit", "MAIL_PORT=1025", "MAIL_STARTTLS=false")
    for service in ("auth", "notification"):
        if not runtime_matches(service, smtp):
            raise Blocked(f"{service} SMTP settings do not match mail mode")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def opener(context=None):
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect(),
                                       urllib.request.HTTPSHandler(context=context))


def probe_ai(env, key):
    if env["DEVFLOW_AI_PROVIDER"] == "openai":
        base = env["OPENAI_BASE_URL"] or "https://api.openai.com"
        if not reviewed_ai_url(base):
            raise Blocked("unsafe OPENAI_BASE_URL")
        request = urllib.request.Request(base + "/v1/models", headers={"Authorization": "Bearer " + key})
        field = "data"
    else:
        request = urllib.request.Request("https://generativelanguage.googleapis.com/v1beta/models",
                                         headers={"x-goog-api-key": key})
        field = "models"
    try:
        with opener().open(request, timeout=20) as response:
            models = json.load(response).get(field)
            if not isinstance(models, list) or not models:
                raise Blocked("AI model list is empty")
    except (OSError, HTTPException, ValueError, AttributeError):
        raise Blocked("AI model list unavailable from host") from None
    print("AI model list reachable from host. Inference and container egress untested.")


def build_record():
    path = STATE / "build.json"
    record = json.loads(path.read_text()) if path.is_file() else None
    if not isinstance(record, dict) or not record.get("config"):
        raise Blocked("missing build/config fingerprint. An approved full up is required")
    return record


def configuration(settings, mode):
    env, secrets, report = plan(settings, mode)
    extra = {}
    for switch, files in (("DEVFLOW_GITHUB_LOGS", ("gitci_github_logs",)),
                          ("DEVFLOW_GITHUB_APP", ("gitci_github_app", "gitci_github_app_key"))):
        if switch in env:
            for name in files:
                path = STATE / "secrets" / name
                if not path.is_file() or not path.stat().st_size:
                    raise Blocked("missing repository binding for " + switch)
                extra[name] = file_hash(path)
    return env, secrets, report, fingerprint(env, {**secrets, **extra})


def check(repo, env_file):
    layout = check_ports(starting=False)
    states = running()
    for service in ("web", "gateway", "auth", "board", "gitci", "ai", "notification",
                    "postgres", "rabbitmq", "redis", "minio", "mailpit"):
        if "(healthy)" not in states.get(service, ""):
            raise Blocked(service + " is not healthy")
    built = build_record()
    if built.get("layout") != layout or not revision(repo).items() <= built.items():
        raise Blocked("build or network layout does not match")
    mode = mail_mode()
    verify_mail(mode)
    env, secrets, _, config = configuration(read_env(env_file), mode)
    if built["config"] != config:
        raise Blocked("configuration changed since build")
    if not runtime_matches("ai", ("AI_PROVIDER=" + env["DEVFLOW_AI_PROVIDER"],
                                  "SPLIT_AI_DETERMINISTIC_FIXTURE=false",
                                  "AI_REQUIRE_PROVIDER=" + env["AI_REQUIRE_PROVIDER"])):
        raise Blocked("AI runtime differs from plan")
    probe_ai(env, secrets["ai_provider_key"])
    print("READY https://devflow.localhost:" + layout["DEVFLOW_EDGE_PORT"])
    return 0


def up(repo, args):
    layout = check_ports()
    mode = STATE / "mail"
    if (mode.exists() or has_data()) and mail_mode() != args.mail:
        raise Blocked("mail mode differs from existing data. Do not reset without permission")
    env, secrets, report, config = configuration(read_env(args.env_file), args.mail)
    built = dict(revision(repo), config=config, layout=layout)
    STATE.mkdir(parents=True, exist_ok=True)
    STATE.chmod(0o700)
    record = STATE / "build.json"
    if args.no_build:
        old = build_record()
        if not built.items() <= old.items() or old.get("jars") != jars(repo):
            raise Blocked("--no-build needs matching sources, configuration, ports and jars")
    record.unlink(missing_ok=True)
    if not args.no_build:
        demo(repo, env, "build")
    built["jars"] = jars(repo)
    if not revision(repo).items() <= built.items():
        raise Blocked("checkout changed while building")
    check_ports()  # A different project may have started while Gradle ran.
    demo(repo, env, "init")
    if write_secrets(secrets) and running():
        demo(repo, env, "stop")
    mode.write_text(args.mail)
    demo(repo, env, "up")
    if args.mail == "local":
        demo(repo, env, "seed")
    if not revision(repo).items() <= built.items() or built["jars"] != jars(repo):
        raise Blocked("checkout or jars changed during up")
    record.write_text(json.dumps(built) + "\n")
    print("Integrations:", json.dumps(report))
    return check(repo, args.env_file)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("up", "check", "status", "stop"))
    parser.add_argument("--repo", type=Path, help="checkout to build, default: current folder")
    parser.add_argument("--env-file", type=Path, default=Path.home() / "Projects/DevFlow/.env.testing")
    parser.add_argument("--mail", choices=("real", "local"), default="local",
                        help="up only. Use real only with permission and test mailbox aliases")
    parser.add_argument("--no-build", action="store_true", help="reuse matching JARs")
    args = parser.parse_args()
    os.umask(0o077)
    try:
        repo = Path(args.repo or sp.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip()).resolve()
        if args.command in ("status", "stop"):
            demo(repo, project_env(), args.command)
            return 0
        if args.command == "check":
            return check(repo, args.env_file)
        return up(repo, args)
    except Blocked as error:
        print("BLOCKED", error)
    except (OSError, ValueError, sp.SubprocessError) as error:
        print("BLOCKED cannot verify stack:", type(error).__name__)
    return 2


if __name__ == "__main__":
    sys.exit(main())
