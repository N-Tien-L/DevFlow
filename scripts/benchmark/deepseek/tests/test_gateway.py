"""Exercise the real Unix socket handler with a fake provider and no credentials."""

import http.client
import io
import json
import socket
import tempfile
import threading
import time
import unittest
from pathlib import Path

from gateway import MODEL, Gateway

MARKER = "private-synthetic-canary"


class Upstream:
    def __init__(self, status, lines, failure):
        self.status = status
        self.lines = lines
        self.failure = failure

    def request(self, *args):
        if self.failure == "send":
            raise ConnectionResetError(104, MARKER)

    def getresponse(self):
        if self.failure == "headers":
            raise http.client.RemoteDisconnected(MARKER)
        result = io.BytesIO(self.lines)
        result.status = self.status
        return result

    def close(self):
        pass


class GatewayTest(unittest.TestCase):
    def simulate(
        self, *, status=200, lines=b"data: [DONE]\n\n", failure=None, **changes
    ):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "gateway"
            with Gateway(
                path,
                MARKER,
                time.monotonic() + 10,
                lambda: Upstream(status, lines, failure),
            ) as server:
                body = {
                    "model": MODEL,
                    "reasoning_effort": "high",
                    "stream": True,
                    "max_tokens": 32000,
                    "messages": [{"content": MARKER}],
                }
                body.update(changes)
                payload = json.dumps(body).encode()
                worker = threading.Thread(target=server.handle_request, daemon=True)
                worker.start()
                with socket.socket(socket.AF_UNIX) as client:
                    client.settimeout(3)
                    client.connect(str(path))
                    client.sendall(
                        b"POST /v1/chat/completions HTTP/1.0\r\nContent-Length: "
                        + str(len(payload)).encode()
                        + b"\r\n\r\n"
                        + payload
                    )
                    while client.recv(4096):
                        pass
                worker.join(3)
                self.assertFalse(worker.is_alive())
                self.assertEqual(server.blocked.is_set(), server.failure is not None)
                self.assertNotIn(MARKER, json.dumps([server.failure, server.requests]))
                return server.failure, server.requests

    def test_success(self):
        failure, requests = self.simulate()
        self.assertIsNone(failure)
        self.assertEqual([r["status"] for r in requests], [200])

    def test_pre_send(self):
        for field, value, stage in [
            ("model", MARKER, "request_model"),
            ("reasoning_effort", "low", "request_effort"),
            ("max_tokens", 123, "request_output"),
            ("fallbacks", [MARKER], "request_routing"),
        ]:
            with self.subTest(field=field):
                d, requests = self.simulate(**{field: value})
                self.assertEqual(d["stage"], stage)
                self.assertEqual(requests, [])
                self.assertFalse(d["sent"])

    def test_transport(self):
        for failure, stage, exc, sent in [
            ("send", "upstream_send", "ConnectionResetError", False),
            ("headers", "upstream_headers", "RemoteDisconnected", True),
        ]:
            d, requests = self.simulate(failure=failure)
            self.assertEqual(
                (d["stage"], d["exception"], d["sent"], len(requests)),
                (stage, exc, sent, int(sent)),
            )
            self.assertIsNone(d["status"])

    def test_response(self):
        for status, lines, stage in [
            (429, b"", "http_status"),
            (200, b"data: private-synthetic-canary\n", "sse_json"),
            (200, b'data: {"model":"private-synthetic-canary"}\n', "response_model"),
            (200, b'data: {"error":"private-synthetic-canary"}\n', "sse_error"),
        ]:
            with self.subTest(stage=stage):
                d, requests = self.simulate(status=status, lines=lines)
                self.assertEqual(
                    (d["stage"], d["status"], len(requests)), (stage, status, 1)
                )

    def test_first_failure_is_persisted_without_payload(self):
        import sys

        from prepare import SRC
        from trial import observe

        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            (p / "source" / SRC).mkdir(parents=True)
            with Gateway(p / "socket", MARKER, time.monotonic() + 5, None) as server:
                server.begin_attempt()
                server.mark("upstream_headers")
                server.fail(http.client.RemoteDisconnected(MARKER))
                server.begin_attempt()
                server.fail(ValueError(MARKER))
                observe(p, [sys.executable, "-c", "import time; time.sleep(2)"], server)
                text = (p / "execution.json").read_text()
                self.assertNotIn(MARKER, text)
                result = json.loads(text)
                self.assertEqual(result["state"], "POLICY_BLOCKED")
                self.assertEqual(result["gateway_failure"]["attempt"], 1)
                self.assertEqual(result["gateway_failure"]["stage"], "upstream_headers")
                self.assertEqual(
                    result["gateway_failure"]["exception"], "RemoteDisconnected"
                )
