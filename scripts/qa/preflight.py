"""Readiness checks. Never source dotenv files or contact providers."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess as sp

PROFILES = {
    "oauth": "GITHUB_OAUTH_TEST_CLIENT_ID GITHUB_OAUTH_TEST_CLIENT_SECRET GITHUB_TEST_ACCOUNT_EMAIL GITHUB_TEST_ACCOUNT_PASSWORD",
    "github": "GITHUB_TEST_ACTIONS_TOKEN",
    "mail": "BREVO_SMTP_LOGIN BREVO_SMTP_KEY BREVO_MAIL_FROM TEST_EMAIL TEST_EMAIL_ADDRESS TEST_EMAIL_APP_PASSWORD",
    "discord": "DISCORD_TEST_WEBHOOK_URL",
    "ai": "GEMINI_API_KEY",
    "turnstile": "VITE_TURNSTILE_SITE_KEY TURNSTILE_SECRET_KEY",
}
TOOLS = {"quick": "git tar python3 openspec", "web": "git tar node npm",
         "backend": "git tar docker", "gate": "git tar docker openssl curl node python3",
         "mobile": "git tar node npm", "device": "adb emulator"}


def configured(folder):
    names = {key for key in os.environ if os.environ[key].strip()}
    for filename in (".env", ".devflow-oauth.env"):
        path = folder / filename
        if path.is_file():
            for line in path.read_text().splitlines():
                key, _, value = line.partition("=")
                if value.strip().strip("' \"") and not value.lstrip().startswith("#"):
                    names.add(key.strip().removeprefix("export "))
    return names


def check(profile, folder):
    if profile in PROFILES:
        absent = set(PROFILES[profile].split()) - configured(folder)
        print("Missing keys: " + ", ".join(sorted(absent)) if absent else "Keys present (not authenticated)")
        return not absent
    missing = [x for x in TOOLS[profile].split() if not shutil.which(x)]
    if profile in {"backend", "gate"}:
        java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.getenv("JAVA_HOME") else "java"
        if not shutil.which(java) or not re.search(r'version "21[."]', sp.run(
                [java, "-version"], capture_output=True, text=True).stderr):
            missing.append("JDK 21")
        if shutil.which("docker"):
            for cmd in (["docker", "info"], ["docker", "compose", "version"]):
                if sp.run(cmd, capture_output=True, timeout=20).returncode:
                    missing.append(" ".join(cmd))
    if profile == "gate" and not missing:
        projects = sp.check_output(["docker", "ps", "--format",
            '{{.Label "com.docker.compose.project"}} {{.Label "com.docker.compose.service"}}'], text=True)
        if any(line.startswith(("devflow-demo ", "split-gate-a-", "dfqa-")) or
               line.endswith((" gateway", " backend")) for line in projects.splitlines()):
            missing.append("idle DevFlow stack slot (leave existing stacks alone)")
    print("Requires: " + ", ".join(missing) if missing else profile + " prerequisites OK")
    return not missing


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=[*PROFILES, *TOOLS])
    parser.add_argument("--env-dir", type=Path, default=Path.cwd())
    args = parser.parse_args()
    raise SystemExit(0 if check(args.profile, args.env_dir) else 2)
