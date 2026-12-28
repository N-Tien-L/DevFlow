"""Loopback frontend for the live Auth HTTP integration fixture."""
import ssl
import threading
from contextlib import contextmanager
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer

import requests


@contextmanager
def edge(lab, oauth=False):
    host = lab.session.headers["Origin"][8:] if oauth else "localhost:39120"

    class Proxy(SimpleHTTPRequestHandler):
        def __init__(self, *args, **kwargs):
            super().__init__(*args, directory=lab.src / "frontend/dist", **kwargs)

        def log_message(self, *args):
            pass

        def do_GET(self):
            if self.headers.get("Host") != host:
                return self.send_error(403)
            if self.path.startswith("/api/v1/"):
                return self.forward()
            if not self.path.startswith("/assets/"):
                self.path = "/index.html"
            super().do_GET()

        def forward(self):
            expected = ("https://" if oauth else "http://") + host
            path = self.path.split("?")[0]
            if (self.headers.get("Host") != host or self.headers.get("Origin", expected) != expected
                    or not path.startswith("/api/v1/auth/")):
                return self.send_error(403)
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 <= size <= 65536:
                return self.send_error(400)
            headers = {k: v for k, v in self.headers.items()
                       if k.lower() in ("authorization", "content-type", "cookie", "accept")}
            if "Origin" in self.headers:
                headers["Origin"] = lab.session.headers["Origin"]
            with requests.Session() as session:
                session.trust_env = False
                r = session.request(self.command, lab.base + self.path, data=self.rfile.read(size),
                                    headers=headers, timeout=35, allow_redirects=False)
            self.send_response(r.status_code)
            for key in ("Content-Type", "Location", "Set-Cookie"):
                for value in r.raw.headers.getlist(key):
                    self.send_header(key, value)
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            try:
                self.wfile.write(r.content)
            except (BrokenPipeError, ConnectionResetError):
                return
            if r.status_code == 200:
                if path == "/api/v1/auth/login" and self.command == "POST":
                    self.server.login = True
                if path == "/api/v1/auth/workspaces" and self.server.login and b"Auth Workspace" in r.content:
                    self.server.passed.set()

        do_POST = forward

    with ThreadingHTTPServer(("127.0.0.1", 28443 if oauth else 39120), Proxy) as server:
        if oauth:
            tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            tls.load_cert_chain(lab.secrets / "tls_fullchain", lab.secrets / "tls_privkey")
            server.socket = tls.wrap_socket(server.socket, server_side=True)
        server.passed = threading.Event()
        server.login = False
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            yield server
        finally:
            server.shutdown()
