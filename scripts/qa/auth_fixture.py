"""Drive only the Auth and Gateway HTTP test fixture, using real provider endpoints."""
import json
from pathlib import Path
import subprocess as sp
import time

from live import SAFE, command, get
from providers import Lab, origin, require


def adapt(path, folder, uid):
    text = path.read_text()
    prefix = "Path.of(" + json.dumps(str(folder)) + ")"
    def read(name):
        return f'Files.readString({prefix}.resolve("{name}"))'
    start = text.index('"--devflow.oauth.github.enabled=true"')
    end = text.index('"--devflow.auth.mfa.active-key', start)
    text = text[:start] + f''' "--devflow.oauth.github.enabled=true",
                "--devflow.oauth.github.client-id=" + {read("client")},
                "--devflow.oauth.github.client-secret=" + {read("secret")},
                "--devflow.turnstile.enabled=true",
                "--devflow.turnstile.secret-key=" + {read("turnstile")},
                "--devflow.verification.frontend-base-url=" + {read("origin")},
                ''' + text[end:]
    text = text.replace('PREBOUND_GITHUB = 9083421;', f'PREBOUND_GITHUB = {int(uid)}L;')
    text = text.replace('"server.port", 0,', '"server.address", "127.0.0.1", "server.port", 0,')
    pos = text.index("    @AfterAll")
    text = text[:pos] + f'''
    @Test
    void liveProviderWindow() throws Exception {{
        Path folder = {prefix};
        Files.writeString(folder.resolve("fixture"), base(gateway) + "\\n" + EMAIL + "\\n" + PASSWORD);
        for (int i = 0; i < 600; i++) {{
            if (Files.exists(folder.resolve("done"))) return;
            Thread.sleep(1000);
        }}
        throw new AssertionError("Live provider window expired");
    }}

''' + text[pos:]
    require("providerUrl +" not in text[start:text.index("owner = start")], "external endpoints")
    path.write_text(text)


class Auth(Lab):
    def start(self):
        args = self.args
        self.secrets = self.root / "auth"
        self.secrets.mkdir(mode=0o700)
        url = origin(args) if "oauth" in args.checks and not args.existing_lan else "https://devflow.localhost"
        uid = 9083421
        if "oauth" in args.checks and not args.existing_lan:
            handle = args.sandbox.split("/")[0]
            if not handle:
                token, = self.keys("GITHUB_TEST_ACTIONS_TOKEN")
                handle = get("https://api.github.com/user", {"Authorization": "Bearer " + token})["login"]
            self.handle = handle
            require(handle and handle.isascii() and handle.replace("-", "").isalnum(), "sandbox owner")
            uid = get("https://api.github.com/users/" + handle)["id"]
            client, secret = self.keys("GITHUB_OAUTH_TEST_CLIENT_ID", "GITHUB_OAUTH_TEST_CLIENT_SECRET")
        else:
            client, secret = "unused", "unused"
        site, turn = self.keys("VITE_TURNSTILE_SITE_KEY", "TURNSTILE_SECRET_KEY") if "turnstile" in args.checks else ("unused", "unused")
        require(not any(k.startswith(("1x0000", "2x0000", "3x0000")) for k in (site, turn)), "real keys")
        for name, value in dict(client=client, secret=secret, turnstile=turn, origin=url).items():
            (self.secrets / name).write_text(value)
        command("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                "-subj", "/CN=devflow.localhost", "-keyout", self.secrets / "tls_privkey",
                "-out", self.secrets / "tls_fullchain")
        test = self.src / "backend/service-auth/src/test/java/io/devflow/split/AuthSplitHttpIntegrationTest.java"
        adapt(test, self.secrets, uid)
        with (self.root / "build.log").open("wb") as log:
            for cmd in (["npm", "ci", "--no-audit", "--no-fund"], ["npm", "run", "build"]):
                sp.run(cmd, cwd=self.src / "frontend", env=dict(SAFE, VITE_SPLIT_STACK="true",
                       VITE_TURNSTILE_REQUIRED="true", VITE_TURNSTILE_SITE_KEY=site),
                       stdout=log, stderr=sp.STDOUT, timeout=300, check=True)
            self.process = sp.Popen(["./gradlew", "--no-build-cache", "--max-workers=2",
                ":service-auth:test", "--tests", "*AuthSplitHttpIntegrationTest.liveProviderWindow"],
                cwd=self.src / "backend", env=SAFE, stdout=log, stderr=sp.STDOUT)
        for _ in range(200):
            if self.process.poll() is not None:
                raise RuntimeError("authentication fixture failed")
            file = self.secrets / "fixture"
            if file.exists() and len(file.read_text().splitlines()) == 3:
                self.base, self.email, self.password = file.read_text().splitlines()
                self.session.headers["Origin"] = url
                self.record("auth-gateway", "PASS")
                return
            time.sleep(1)
        raise TimeoutError()

    def finish(self):
        if hasattr(self, "process"):
            (self.secrets / "done").touch()
            require(self.process.wait(timeout=120) == 0, "fixture exit")
        self.session.close()

    def oauth(self):
        from edge import edge
        with edge(self, oauth=True):
            self.browser("oauth", dict(origin=origin(self.args), handle=self.handle,
                         profile=str(Path.home() / ".local/state/devflow-lan-smoke/playwright")))

    def turnstile(self):
        from challenge import verify
        verify(self)
