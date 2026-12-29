"""Exercise local tools over MCP stdio in the isolated dry-run home."""

import json
import subprocess
from pathlib import Path

cfg = json.loads((Path.home() / ".config/opencode/opencode.json").read_text())
cmd = cfg["mcp"]["context-mode"]["command"]
with subprocess.Popen(
    cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True
) as server:

    def call(method, params, number=None):
        request = {"jsonrpc": "2.0", "method": method, "params": params}
        if number:
            request["id"] = number
        server.stdin.write(json.dumps(request) + "\n")
        server.stdin.flush()
        if number:
            for line in server.stdout:
                reply = json.loads(line)
                if reply.get("id") == number:
                    return reply["result"]
            raise RuntimeError("MCP stopped")

    try:
        info = call(
            "initialize",
            {
                "protocolVersion": "2025-03-26",
                "capabilities": {},
                "clientInfo": {"name": "offline", "version": "1"},
            },
            1,
        )
        call("notifications/initialized", {})
        names = {t["name"] for t in call("tools/list", {}, 2)["tools"]}
        if not {"ctx_execute", "ctx_search", "ctx_index"} <= names:
            raise RuntimeError("Incomplete MCP tools")
        for i, (name, args) in enumerate(
            [
                (
                    "ctx_index",
                    {"content": "dryrunmarker isolated metadata", "source": "offline"},
                ),
                ("ctx_search", {"queries": ["dryrunmarker"]}),
                ("ctx_execute", {"language": "shell", "code": "echo dryrunmarker"}),
            ],
            3,
        ):
            result = call("tools/call", {"name": name, "arguments": args}, i)
            if result.get("isError") or (i > 3 and "dryrunmarker" not in str(result)):
                raise RuntimeError(name)
        print(info["serverInfo"]["version"])
    finally:
        server.terminate()
        server.wait(timeout=5)
