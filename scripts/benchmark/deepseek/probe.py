"""Executed inside the network namespace. Only query local runtime metadata."""

import base64
import json
import os
import secrets
import subprocess
import time
import urllib.request
from pathlib import Path

key = secrets.token_urlsafe()
os.environ["OPENCODE_PASSWORD"] = key
headers = {
    "Authorization": "Basic " + base64.b64encode(("opencode:" + key).encode()).decode()
}
version = subprocess.check_output(["opencode2", "--version"], text=True).strip()
rtk = subprocess.check_output(["rtk", "--version"], text=True).strip()
with subprocess.Popen(
    ["opencode2", "serve", "--hostname", "127.0.0.1", "--port", "4182"],
    stdout=subprocess.DEVNULL,
) as server:
    try:
        for _ in range(100):
            time.sleep(0.1)
            try:
                req = urllib.request.Request(
                    "http://127.0.0.1:4182/api/model?directory=" + os.getcwd(),
                    headers=headers,
                )
                with urllib.request.urlopen(req, timeout=5) as response:
                    data = json.load(response)["data"]
            except OSError:
                continue
            for m in data:
                if (
                    m["providerID"] == "surplus"
                    and m["id"]
                    == json.loads(
                        Path.home()
                        .joinpath(".config/opencode/opencode.json")
                        .read_text()
                    )["model"].split("/")[1]
                ):
                    print(
                        json.dumps(
                            {
                                "version": version,
                                "rtk": rtk,
                                "model": m["id"],
                                "limit": m["limit"],
                                "variants": [v["id"] for v in m["variants"]],
                            }
                        )
                    )
                    raise SystemExit
        raise RuntimeError("Missing local metadata")
    finally:
        server.terminate()
        server.wait(timeout=5)
