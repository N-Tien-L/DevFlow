"""Private single-use split lab. Never attach to an existing development project."""
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import ssl
import subprocess as sp

import requests

from live import QA, HOME, SAFE, STATE, Blocked, credentials, command


def require(condition, label):
    if not condition:
        raise AssertionError(label)


def origin(args):
    value = args.oauth_origin
    if not value:
        config = HOME / ".local/state/devflow-lan-smoke/stack.env"
        if config.is_file():
            value = next((l.partition("=")[2] for l in config.read_text().splitlines()
                          if l.startswith("FRONTEND_BASE_URL=")), "")
    if not re.fullmatch(r"https://[a-zA-Z0-9.-]+", value):
        raise Blocked("set registered --oauth-origin https://HOST")
    return value


class Lab:
    def __init__(self, args, root):
        self.args = args
        self.root = root.resolve()
        self.project = root.name.lower()
        if (self.root.parent != STATE / "labs" or root.is_symlink() or
                not re.fullmatch("dfqa-[A-Za-z0-9]{8}", root.name) or
                (root / ".qa-lab").read_text().strip() != self.project or
                (root / ".started").exists()):
            raise Blocked("need a fresh prepared lab")
        self.src = root / "src"
        self.secrets = self.src / "state/secrets"
        self.env = dict(SAFE, COMPOSE_PROJECT_NAME=self.project)
        self.base = "https://devflow.localhost:28443"
        self.session = requests.Session()
        self.session.trust_env = False
        self.session.headers.update(Origin=self.base)
        self.session.verify = str(self.secrets / "tls_fullchain")

    def record(self, name, result):
        self.args.evidence[name] = result
        print(name, result, flush=True)

    def keys(self, *names):
        return credentials(self.args.env_dir, *names)

    def stack(self, *cmd):
        with (self.root / "compose.log").open("ab") as log:
            sp.run(["bash", "scripts/split/qa-local.sh", *cmd], cwd=self.src, env=self.env,
                   check=True, stdout=log, stderr=sp.STDOUT, timeout=900)

    def secret(self, name, data):
        path = self.secrets / name
        if path.exists():
            path.chmod(0o600)
        path.write_text(data)
        path.chmod(0o444)

    def sql(self, db, query):
        return command("docker", "exec", "-i", self.project + "-postgres-1",
                       "psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres",
                       "-d", "devflow_" + db, data=query.encode()).strip()

    def start(self):
        script = self.src / "scripts/split/qa-local.sh"
        script.write_text(script.read_text().replace('== ci-summaries ]]', '== ci-summaries || "${1:-}" == compose ]]').replace('case $1 in', '''case $1 in
    init-only) create_credentials ;;
    compose) shift; stack "$@" ;;'''))
        self.stack("init-only")
        gemini, = self.keys("GEMINI_API_KEY")
        self.secret("ai_provider_key", gemini)
        self.env.update(DEVFLOW_AI_OFFLINE="false", DEVFLOW_CHAT_WEBHOOKS="true")
        (self.root / ".started").touch()
        self.stack("up")
        self.stack("seed")
        self.email = self.sql("auth", "select email from users where email like 'owner+%@fixture.devflow.local'")
        self.password = (self.secrets / "logins/owner").read_text().strip()
        self.record("seed", "PASS")

    def configure(self, extra, *services):
        path = self.src / "provider.yml"
        path.write_text("services:\n" + extra)
        self.stack("compose", "-f", path.name, "up", "-d", "--no-deps",
                   "--force-recreate", "--wait", *services)

    def request(self, path, body=None, method=None, **kwargs):
        response = self.session.request(method or ("POST" if body is not None else "GET"),
            self.base + "/api/v1" + path, json=body, allow_redirects=False, timeout=40, **kwargs)
        response.raise_for_status()
        return response.json() if response.content else {}

    def browser(self, mode, data):
        modules = os.getenv("QA_NODE_MODULES", str(HOME / ".local/state/devflow-lan-smoke/playwright/node_modules"))
        cert = ssl.PEM_cert_to_DER_cert((self.secrets / "tls_fullchain").read_text())
        key = sp.check_output(["openssl", "x509", "-inform", "DER", "-pubkey", "-noout"], input=cert)
        der = sp.check_output(["openssl", "pkey", "-pubin", "-outform", "DER"], input=key)
        pin = base64.b64encode(hashlib.sha256(der).digest()).decode()
        result = sp.run(["node", QA / "provider.cjs"], env=dict(SAFE, NODE_PATH=modules),
                        input=json.dumps(dict(mode=mode, pin=pin, **data)).encode(),
                        capture_output=True, timeout=240)
        for label in result.stdout.decode().splitlines():
            if label in ("callback", "exchange", "account", "logout", "bell", "reload"):
                self.record(label, "PASS")
        result.check_returncode()

    def notifications(self):
        from delivery import run
        run(self)


def prepare(args):
    from preflight import check
    if not check("gate", Path.cwd()):
        raise Blocked("check gate dependencies and stack slot")
    out = command(QA / "setup-lab.sh", "HEAD")
    root = Path(out.splitlines()[0].removeprefix("Lab: "))
    print("Lab:", root, flush=True)
    args.cleanup = root
    lab = Lab(args, root)
    with (root / "build.log").open("wb") as log:
        sp.run(["./gradlew", "--max-workers=2", ":splitBootJars"], cwd=lab.src / "backend",
               env=SAFE, stdout=log, stderr=sp.STDOUT, check=True, timeout=900)
    lab.start()
    return lab
