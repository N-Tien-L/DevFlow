"""Host-only inference gate. Never log headers, payloads or generated text."""

import http.client
import http.server
import json
import socketserver
import sqlite3
import sys
import threading
import time

from prepare import DB, MODEL, require

HOST = "api.surplusintelligence.ai"


def credential():
    with sqlite3.connect(DB.as_uri() + "?mode=ro", uri=True) as db:
        rows = db.execute(
            "select json_extract(value,'$.key') from credential where integration_id='surplus' and active=1"
        ).fetchall()
    require(len(rows) == 1 and rows[0][0], "Expected one active credential")
    return rows[0][0]


def check_budget(key):
    def read(path):
        conn = http.client.HTTPSConnection(HOST, timeout=12)
        try:
            conn.request(
                "GET", "/v1/" + path, headers={"Authorization": "Bearer " + key}
            )
            response = conn.getresponse()
            require(response.status == 200, "Cannot verify budget")
            return json.load(response)[path]
        finally:
            conn.close()

    matches = [
        k
        for k in read("keys")
        if not k["disabled"]
        and k["key_type"] == "buyer"
        and k["key_prefix"]
        and key.startswith(k["key_prefix"].rstrip(".…"))
    ]
    require(len(matches) == 1 and matches[0]["budget_ref"], "Ambiguous key")
    limits = [b for b in read("budgets") if b["budget_ref"] == matches[0]["budget_ref"]]
    require(
        len(limits) == 1
        and limits[0]["scope_type"] == "key"
        and limits[0]["status"] == "active"
        and limits[0]["hard_stop"] is True
        and 0 < limits[0]["limit_month_micro"] <= 10000000,
        "Existing monthly hard stop not confirmed",
    )


def validated(body, mark=lambda stage: None):
    mark("request_json")
    msg = json.loads(body)
    mark("request_model")
    require(msg.get("model") == MODEL, "Model mismatch")
    mark("request_effort")
    require(msg.get("reasoning_effort") == "high", "Effort mismatch")
    mark("request_stream")
    require(msg.get("stream") is True, "Streaming required")
    mark("request_routing")
    require(
        not any(k in msg for k in ("models", "fallbacks", "fallback_models")),
        "Unexpected routing",
    )
    mark("request_output")
    if "max_tokens" not in msg and "max_completion_tokens" not in msg:
        msg["max_tokens"] = 32000
    limits = [msg[k] for k in ("max_tokens", "max_completion_tokens") if k in msg]
    require(limits == [32000], "Output mismatch")
    # Do not advertise delegation to the provider.
    mark("request_tools")
    if "tools" in msg:
        msg["tools"] = [
            t
            for t in msg["tools"]
            if t["function"]["name"] not in ("task", "agent", "subagent")
        ]
    return json.dumps(msg, ensure_ascii=False).encode()


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        server = self.server
        conn = None
        server.begin_attempt()
        try:
            require(
                self.path == "/v1/chat/completions" and not server.blocked.is_set(),
                "Wrong route",
            )
            server.mark("request_length")
            size = int(self.headers["Content-Length"])
            require(
                0 < size <= 32 * 1024 * 1024
                and not self.headers.get("Transfer-Encoding"),
                "Bad length",
            )
            server.mark("request_read")
            body = validated(self.rfile.read(size), server.mark)
            server.mark("deadline")
            require(time.monotonic() < server.deadline, "Deadline")
            server.mark("upstream_connect")
            conn = server.connect()
            server.mark("upstream_send")
            conn.request(
                "POST",
                self.path,
                body,
                {
                    "Content-Type": "application/json",
                    "Authorization": "Bearer " + server.secret,
                },
            )
            record = {"time": time.time(), "status": None}
            server.requests.append(record)
            server.mark("upstream_headers")
            response = conn.getresponse()
            record["status"] = response.status
            server.mark("http_status")
            require(response.status == 200, "Upstream failure")
            server.mark("client_headers")
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            server.mark("sse_read")
            for line in response:
                if line.startswith(b"data:") and line[5:].strip() not in (
                    b"[DONE]",
                    b"",
                ):
                    server.mark("sse_json")
                    data = json.loads(line[5:])
                    server.mark("response_model")
                    require(data.get("model", MODEL) == MODEL, "Response mismatch")
                    server.mark("sse_error")
                    require("error" not in data, "Response error")
                server.mark("client_write")
                self.wfile.write(line)
                server.mark("sse_read")
            server.mark("complete")
        except (
            OSError,
            ValueError,
            KeyError,
            TypeError,
            RuntimeError,
            http.client.HTTPException,
        ) as exc:
            server.fail(exc)
            self.close_connection = True
        finally:
            if conn:
                conn.close()


class Gateway(socketserver.UnixStreamServer):
    def __init__(self, path, secret, deadline, connect):
        self.secret = secret
        self.deadline = deadline
        self.blocked = threading.Event()
        self.requests = []
        self.failure = None
        self.attempt = 0
        self.start_count = 0
        self.stage = "handler"
        self.connect = connect
        super().__init__(str(path), Handler)

    # UnixStreamServer handles one request at a time. Preserve the first error
    # even if the client reconnects before the supervisor observes the block.
    def begin_attempt(self):
        self.attempt += 1
        self.start_count = len(self.requests)
        self.mark("request_route")

    def mark(self, stage):
        self.stage = stage

    def fail(self, exc):
        if self.failure is None:
            sent = len(self.requests) > self.start_count
            status = self.requests[-1]["status"] if sent else None
            # No exception messages, request arguments, headers, URLs or SSE text.
            self.failure = {
                "time": time.time(),
                "attempt": self.attempt,
                "stage": self.stage,
                "exception": type(exc).__name__,
                "errno": exc.errno
                if isinstance(exc, OSError) and type(exc.errno) is int
                else None,
                "sent": sent,
                "status": status if type(status) is int else None,
            }
        self.blocked.set()

    def handle_error(self, *args):
        self.fail(sys.exception())
