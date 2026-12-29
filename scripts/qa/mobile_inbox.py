"""Check the Expo inbox on the QA emulator, with a loopback API adapter."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import re
import shlex
import threading
import time
from xml.etree import ElementTree

import requests

from live import SDK, command, device
from providers import require


def tap(shell, node):
    x, y, right, bottom = map(int, re.findall(r"\d+", node.get("bounds")))
    shell("shell", "input", "tap", str((x + right) // 2), str((y + bottom) // 2))


def screen(shell):
    shell("shell", "uiautomator", "dump", "/sdcard/qa.xml")
    return list(ElementTree.fromstring(shell("exec-out", "cat", "/sdcard/qa.xml")).iter("node"))


def verify(lab, summary):
    class Adapter(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def forward(self):
            if self.headers.get("Host") != "127.0.0.1:38656" or not self.path.startswith("/api/v1/"):
                return self.send_error(404)
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 <= size <= 65536:
                return self.send_error(413)
            headers = {k: v for k, v in self.headers.items()
                       if k.lower() in ("authorization", "content-type", "if-match")}
            with requests.Session() as session:
                session.trust_env = False
                r = session.request(self.command, lab.base + self.path, data=self.rfile.read(size),
                                    headers=headers, verify=lab.session.verify, timeout=25, allow_redirects=False)
            self.send_response(r.status_code)
            for key in ("Content-Type", "ETag"):
                if key in r.headers:
                    self.send_header(key, r.headers[key])
            self.end_headers()
            self.wfile.write(r.content)

        do_GET = do_POST = do_PATCH = do_PUT = forward

    def inbox(shell):
        shell("reverse", "tcp:38656", "tcp:38656")
        for field, value in (("email-input", lab.email), ("password-input", lab.password),
                             ("submit-button", None)):
            node = next(n for n in screen(shell) if n.get("resource-id") == "login-" + field)
            tap(shell, node)
            if value:
                time.sleep(0.6)
                command(SDK / "platform-tools/adb", "-s", "emulator-5580", "shell",
                        data=("input text " + shlex.quote(value) + "\ninput keyevent 4\n").encode())
            time.sleep(1)
        opened = False
        for _ in range(16):
            nodes = screen(shell)
            cards = [n for n in nodes if n.get("resource-id", "").startswith("triage-ci-card-")]
            if cards:
                lab.record("android-ci-cards", len(cards))
                count = next((n.get("text") for n in nodes
                              if n.get("resource-id") == "triage-kpi-ci-count"), None)
                if count and count.isdigit():
                    lab.record("android-ci-count", int(count))
                    require(int(count) == 1, "wrong mobile CI count")
                require(any(summary in n.get("text", "") for n in nodes), "mobile content")
                require(len(cards) == 1, "duplicate mobile cards")
                return
            if not opened:
                tab = next((n for n in nodes if "Hộp thư" in
                            (n.get("text", "") + n.get("content-desc", ""))), None)
                if tab is not None:
                    tap(shell, tab)
                    opened = True
            time.sleep(2)
        raise AssertionError("mobile inbox timeout")

    with ThreadingHTTPServer(("127.0.0.1", 38656), Adapter) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            lab.args.inbox = inbox
            device(lab.args)
        finally:
            server.shutdown()
            del lab.args.inbox
