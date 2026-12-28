"""Use the real Cloudflare widget in an Orca browser. No challenge automation."""
import json
import re
import subprocess as sp
import time
from edge import edge

from providers import Blocked, require


def orca(*args, data=None):
    return sp.run(["orca", *args], input=data, capture_output=True, timeout=25,
                  check=True, text=True).stdout


def verify(lab):
    login = dict(email=lab.email, password=lab.password)
    for label, extra in (("missing", {}), ("invalid", {"turnstileToken": "qa-invalid"})):
        r = lab.session.post(lab.base + "/api/v1/auth/login", json={**login, **extra}, timeout=25)
        require(r.status_code == 400 and r.json().get("code") == "BOT_CHALLENGE_FAILED", label)
        lab.record(label, "PASS")
    with edge(lab) as server:
        page = None
        try:
            url = "http://localhost:39120/login"
            page = json.loads(orca("tab", "create", "--url", url, "--json"))["result"]["browserPageId"]
            for _ in range(30):
                snap = orca("snapshot", "--page", page, "--interactive")
                fields = re.findall(r'textbox .*?ref=(e\d+)', snap)
                button = re.search(r'button "Đăng nhập".*?ref=(e\d+)', snap)
                if url in snap and len(fields) == 2 and button:
                    break
                time.sleep(1)
            else:
                raise Blocked("check Orca login form")
            for ref, value in zip(fields, (lab.email, lab.password)):
                orca("fill", "--page", page, "--element", "@" + ref, "--value-stdin", "--json", data=value)
            print("Complete any interactive Cloudflare challenge in the new localhost tab.", flush=True)
            for _ in range(90):
                ready = orca("eval", "--page", page, "--expression",
                             "!!document.querySelector('[name=cf-turnstile-response]')?.value", "--json")
                if str(json.loads(ready)["result"]["result"]).lower() == "true":
                    break
                time.sleep(1)
            else:
                raise Blocked("widget did not complete")
            orca("click", "--page", page, "--element", "@" + button[1], "--json")
            require(server.passed.wait(40), "login and workspaces")
            lab.record("widget-login-workspaces", "PASS")
        finally:
            if page:
                for tab in json.loads(orca("tab", "list", "--json"))["result"]["tabs"]:
                    if tab["browserPageId"] == page:
                        orca("tab", "close", "--index", str(tab["index"]), "--json")
                        break
